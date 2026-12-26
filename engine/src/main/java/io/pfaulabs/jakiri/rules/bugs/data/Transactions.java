package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Which code runs inside of a transaction, and which without one.
@UtilityClass
public final class Transactions {
    private static final int MAX_CALLS = 6;
    private static final int MAX_CALLERS = 3;

    /// Annotations of methods that run in a thread without a request.
    private static final Set<String> BACKGROUND = Set.of(
            "Async", "JmsListener", "KafkaListener", "RabbitListener", "Scheduled", "SqsListener", "StreamListener");

    private static final Pattern OTHER_STORES =
            Pattern.compile(".*\\.(?:mongodb|redis|elasticsearch|cassandra|neo4j|r2dbc|jdbc)\\..*");

    /// The names of calls that change a database, as in [Remote#isWrite].
    private static final Pattern WRITE = Pattern.compile(
            "(?:add|batchUpdate|create|delete|insert|merge|persist|remove|save|store|update|upload|upsert|executeUpdate).*");

    /// A method, and the calls that lead to it.
    record Visit(Method method, List<Caller> way) {}

    /// Whether the framework starts the method in a thread without a request.
    public static boolean isBackground(CodeFlow flow, Method method) {
        return flow.components().has(method.key(), a -> BACKGROUND.contains(a.simpleName()));
    }

    public static boolean isHandler(CodeFlow flow, Method method) {
        var declaration = flow.components().declaration(method.key());
        return declaration != null && Components.isHandler(declaration);
    }

    /// Whether the method opens a transaction or joins one.
    static boolean isTransactional(CodeFlow flow, Method method) {
        var annotation = flow.components().annotation(method, CallInTransactionRule.TRANSACTIONAL);
        return annotation != null && annotation.settings().stream().noneMatch(CallInTransactionRule::isNoTransaction);
    }

    /// The nearest method with a transaction that the code of this one runs in, itself or a caller, or null.
    static @Nullable Method around(CodeFlow flow, Method method) {
        var seen = new TreeSet<String>();
        var pending = List.of(method);
        for (var depth = 0; depth <= MAX_CALLERS && !pending.isEmpty(); depth++) {
            var next = new ArrayList<Method>();
            for (var known : pending) {
                if (isTransactional(flow, known)) {
                    return known;
                }
                if (seen.add(known.key()) && !AfterCommitWriteRule.leaves(flow, known)) {
                    flow.program().callers(known).forEach(c -> next.add(c.method()));
                }
            }
            pending = next;
        }
        return null;
    }

    /// Visits what a method runs outside of any transaction.
    static void visitWithout(CodeFlow flow, Method start, Consumer<Visit> visitor) {
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<Visit>();
        pending.add(new Visit(start, List.of()));
        while (!pending.isEmpty()) {
            var visit = pending.remove();
            var method = visit.method();
            if (!seen.add(method.key())
                    || visit.way().size() > MAX_CALLS
                    || flow.components().annotation(method, CallInTransactionRule.TRANSACTIONAL) != null) {
                continue;
            }
            visitor.accept(visit);
            for (var i : method.code()) {
                for (var target : flow.functions().startedBy(method, i)) {
                    var way = new ArrayList<>(visit.way());
                    way.add(new Caller(method, i));
                    pending.add(new Visit(target, way));
                }
            }
        }
    }

    /// The calls from one of a method to the nearest change of the database, or an empty list if it leads to none.
    static List<Caller> wayToChange(CodeFlow flow, Method method, Instruction call) {
        if (flow.remote().way(method, Kind.DATABASE, call).isEmpty()) {
            return List.of();
        }
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<List<Caller>>();
        pending.add(List.of(new Caller(method, call)));
        while (!pending.isEmpty()) {
            var way = pending.remove();
            var last = way.get(way.size() - 1);
            if (flow.remote().kindOf(last.call()) == Kind.DATABASE) {
                if (isChange(flow, way)) {
                    return way;
                }
            } else if (way.size() < MAX_CALLS) {
                for (var target : flow.functions().startedBy(last.method(), last.call())) {
                    if (seen.add(target.key())) {
                        target.code().stream()
                                .filter(i -> i.isCall() || i.op() == Op.NEW)
                                .map(i -> Stream.concat(way.stream(), Stream.of(new Caller(target, i)))
                                        .toList())
                                .forEach(pending::add);
                    }
                }
            }
        }
        return List.of();
    }

    /// Whether a way to the database ends in a change of what it holds. A listener called `created` may only read, so
    /// the names of the methods on the way count only if the call itself runs any statement.
    public static boolean isChange(CodeFlow flow, List<Caller> way) {
        var call = way.get(way.size() - 1).call();
        var declaration = flow.components().declaration(call.symbol());
        var annotations = declaration == null ? List.<AnnotationFact>of() : declaration.annotations();
        if (annotations.stream().anyMatch(a -> a.simpleName().equals("Modifying"))) {
            return true;
        }
        if (annotations.stream().anyMatch(a -> a.fqName().equals(UpdateQueryRule.QUERY))) {
            return annotations.stream().anyMatch(UpdateQueryRule::changes);
        }
        return WRITE.matcher(call.name()).matches()
                || (call.name().startsWith("execute")
                        && Remote.isWrite(way.subList(way.size() > 1 ? 1 : 0, way.size())));
    }

    /// Whether the type is a Spring Data repository on top of JPA, or its `EntityManager`.
    static boolean isJpa(Program program, CodeFlow flow, String type) {
        if (type.contains(".persistence.EntityManager")) {
            return true;
        }
        var types = flow.program().supertypes(type);
        return types.contains("org.springframework.data.repository.Repository")
                && types.stream().noneMatch(t -> OTHER_STORES.matcher(t).matches())
                && program.prodDecls.stream()
                        .flatMap(d -> d.decl().annotations().stream())
                        .anyMatch(a -> a.fqName().endsWith(".persistence.Entity"));
    }
}
