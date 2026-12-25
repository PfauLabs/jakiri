package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports the use of a lazy JPA relation in code without a session, such as a scheduled task.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LazyOutsideTransactionRule {
    private static final int MAX_CALLS = 6;
    private static final String SPRING_DATA = "org.springframework.data.repository.Repository";
    private static final Set<String> TRANSACTIONAL = Set.of(
            "org.springframework.transaction.annotation.Transactional",
            "jakarta.transaction.Transactional",
            "javax.transaction.Transactional");
    /// Annotations of methods that run in a thread without a request.
    private static final Set<String> BACKGROUND = Set.of(
            "Async", "JmsListener", "KafkaListener", "RabbitListener", "Scheduled", "SqsListener", "StreamListener");
    private static final Set<String> TO_MANY = Set.of("ElementCollection", "ManyToMany", "OneToMany");
    private static final Set<String> TO_ONE = Set.of("ManyToOne", "OneToOne");
    /// Calls that a proxy answers without the database.
    private static final Set<String> KNOWN_TO_PROXY = Set.of("getId", "id", "getClass");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, Finding.Item> findings = new TreeMap<>();

    /// The call of a repository, and where it is.
    private record Query(Method method, Instruction call) {}

    /// A method that runs without a session, and the calls that lead to it.
    private record Visit(Method method, List<Caller> way) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LazyOutsideTransactionRule(program, program.flow(), rule);
        if (check.hasSetting("enable_lazy_load_no_trans", "true")) {
            return List.of();
        }
        var isOpenInView = !check.hasSetting("spring.jpa.open-in-view", "false");
        for (var method : check.flow.reportableMethods()) {
            var isBackground = check.flow.components().has(method.key(), a -> BACKGROUND.contains(a.simpleName()));
            var declaration = check.flow.components().declaration(method.key());
            if (isBackground || (!isOpenInView && declaration != null && Components.isHandler(declaration))) {
                check.follow(method);
            }
        }
        return List.copyOf(check.findings.values());
    }

    private boolean hasSetting(String key, String value) {
        return program.facts.config().stream()
                .anyMatch(e -> e.key().endsWith(key) && e.value().equalsIgnoreCase(value));
    }

    private void follow(Method start) {
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<Visit>();
        pending.add(new Visit(start, List.of()));
        while (!pending.isEmpty()) {
            var visit = pending.remove();
            var method = visit.method();
            if (!seen.add(method.key())
                    || visit.way().size() > MAX_CALLS
                    || flow.components().annotation(method, TRANSACTIONAL) != null) {
                continue;
            }
            checkMethod(start, visit);
            for (var i : method.code()) {
                for (var target : flow.functions().startedBy(method, i)) {
                    var way = new ArrayList<>(visit.way());
                    way.add(new Caller(method, i));
                    pending.add(new Visit(target, way));
                }
            }
        }
    }

    private void checkMethod(Method start, Visit visit) {
        var method = visit.method();
        for (var i : method.code()) {
            var relation = i.op() == Op.CALL && i.args().size() == 1 ? relation(i) : null;
            if (relation != null && isUsed(method, i, relation)) {
                var query = queryFor(method, i.arg(0), relation, 0);
                if (query != null && !fetches(query.call(), relation)) {
                    findings.putIfAbsent(
                            method.key() + "#" + relation.key(), finding(start, visit, i, relation, query));
                }
            }
        }
    }

    /// The lazy relation of an entity that a getter returns, or null.
    private @Nullable DeclFact relation(Instruction getter) {
        var owner = Keys.owner(getter.symbol());
        if (!flow.components().has(owner, a -> a.simpleName().equals("Entity"))) {
            return null;
        }
        for (var member : program.declsByOwner.getOrDefault(owner, List.of())) {
            var field = member.decl();
            if (field.kind() == DeclKind.FIELD
                    && CodeFlow.propertyOf(getter.name()).equals(field.name().toLowerCase(Locale.ROOT))
                    && field.annotations().stream().anyMatch(LazyOutsideTransactionRule::isLazy)) {
                return field;
            }
        }
        return null;
    }

    private static boolean isLazy(AnnotationFact annotation) {
        var settings = String.join(" ", annotation.settings());
        return annotation.fqName().contains(".persistence.")
                && ((TO_MANY.contains(annotation.simpleName()) && !settings.contains("EAGER"))
                        || (TO_ONE.contains(annotation.simpleName()) && settings.contains("LAZY")));
    }

    /// Whether the method asks the relation for something that is not loaded yet.
    private static boolean isUsed(Method method, Instruction getter, DeclFact relation) {
        var isOne = relation.annotations().stream().anyMatch(a -> TO_ONE.contains(a.simpleName()));
        return method.code().stream()
                .anyMatch(i -> i.op() == Op.CALL
                        && Loop.isSame(method, i.arg(0), getter.to())
                        && !(isOne && KNOWN_TO_PROXY.contains(i.name())));
    }

    /// The call of a repository that an entity comes from, or null.
    private @Nullable Query queryFor(Method method, int register, DeclFact relation, int depth) {
        if (depth > 3) {
            return null;
        }
        for (var loop : Loop.in(method)) {
            if (Loop.isSame(method, register, loop.element())) {
                return queryFor(method, loop.collection(), relation, depth + 1);
            }
        }
        var origin = flow.onlyOrigin(method, register);
        if (origin == null || origin.op() != Op.CALL) {
            return null;
        }
        var receiver = origin.detail().isEmpty() ? Keys.owner(origin.symbol()) : origin.detail();
        if (flow.program().supertypes(receiver).contains(SPRING_DATA)) {
            return new Query(method, origin);
        }
        var targets = flow.program().allTargets(origin);
        if (targets.size() == 1) {
            return returnedBy(targets.get(0), relation, depth);
        }
        return origin.symbol().startsWith("java.util.Optional#")
                        || origin.symbol().startsWith("org.springframework.data.domain.")
                ? queryFor(method, origin.arg(0), relation, depth + 1)
                : null;
    }

    /// The query whose result a method hands on without a look at the relation, or null. Its own transaction, if there
    /// is one, ends when it returns.
    private @Nullable Query returnedBy(Method called, DeclFact relation, int depth) {
        Query found = null;
        for (var i : called.code()) {
            if (i.op() == Op.CALL
                    && (relation.equals(relation(i)) || i.symbol().startsWith("org.hibernate.Hibernate#"))) {
                return null;
            }
            if (i.op() == Op.RETURN && !i.args().isEmpty()) {
                found = queryFor(called, i.arg(0), relation, depth + 1);
                if (found == null) {
                    return null;
                }
            }
        }
        return found;
    }

    /// Whether the query loads the relation right away.
    private boolean fetches(Instruction query, DeclFact relation) {
        return flow.components()
                .has(
                        query.symbol(),
                        a -> a.simpleName().equals("EntityGraph")
                                || a.stringArgs().stream()
                                        .map(s -> s.toLowerCase(Locale.ROOT))
                                        .anyMatch(s -> s.contains("fetch")
                                                && s.contains(relation.name().toLowerCase(Locale.ROOT))));
    }

    private Finding.Item finding(Method start, Visit visit, Instruction getter, DeclFact relation, Query query) {
        var method = visit.method();
        var evidence = new ArrayList<String>();
        evidence.add("`" + flow.nameOf(start) + "` starts without a transaction" + flow.at(start));
        evidence.addAll(flow.describeCalls(visit.way()));
        evidence.add("the session of " + flow.callName(query.call()) + " is closed when it returns"
                + flow.at(query.method(), query.call()));
        evidence.add("the relation is lazy (" + relation.pos().location() + ")");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + relation.key())
                .message("`" + relation.name()
                        + "` is not loaded and there is no session, so this throws `LazyInitializationException`")
                .pos(flow.posOf(method, getter))
                .evidence(evidence)
                .fix("load it with the query (`join fetch` or `@EntityGraph`), or put `@Transactional` on the method")
                .legitIf("a caller opens a transaction in another way — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
