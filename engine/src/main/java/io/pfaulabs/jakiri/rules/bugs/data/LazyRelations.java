package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Relations of JPA entities that are only loaded when somebody asks for them.
@RequiredArgsConstructor
final class LazyRelations {
    static final Set<String> TO_MANY = Set.of("ElementCollection", "ManyToMany", "OneToMany");
    private static final Set<String> TO_ONE = Set.of("ManyToOne", "OneToOne");
    /// Calls that a proxy answers without the database.
    private static final Set<String> KNOWN_TO_PROXY = Set.of("getId", "id", "getClass");
    private static final int MAX_DEPTH = 5;

    private final Program program;
    private final CodeFlow flow;

    /// The lazy relation of an entity that a getter returns, or null.
    @Nullable DeclFact of(Instruction getter) {
        if (getter.op() != Op.CALL || getter.args().size() != 1) {
            return null;
        }
        var owner = Keys.owner(getter.symbol());
        if (!flow.components().has(owner, a -> a.simpleName().equals("Entity"))) {
            return null;
        }
        for (var member : program.declsByOwner.getOrDefault(owner, List.of())) {
            var field = member.decl();
            if (field.kind() == DeclKind.FIELD
                    && CodeFlow.propertyOf(getter.name()).equals(field.name().toLowerCase(Locale.ROOT))
                    && field.annotations().stream().anyMatch(LazyRelations::isLazy)) {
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
    static boolean isUsed(Method method, Instruction getter, DeclFact relation) {
        var isOne = relation.annotations().stream().anyMatch(a -> TO_ONE.contains(a.simpleName()));
        return Loop.in(method).stream().anyMatch(l -> Loop.isSame(method, l.collection(), getter.to()))
                || method.code().stream()
                        .anyMatch(i -> i.op() == Op.CALL
                                && Loop.isSame(method, i.arg(0), getter.to())
                                && !(isOne && KNOWN_TO_PROXY.contains(i.name())));
    }

    /// The call of a repository that an entity or a list of them comes from, or null.
    @Nullable Caller queryFor(Method method, int register, DeclFact relation) {
        return queryFor(method, register, relation, 0);
    }

    private @Nullable Caller queryFor(Method method, int register, DeclFact relation, int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        }
        for (var loop : Loop.in(method)) {
            if (Loop.isSame(method, register, loop.element())) {
                return queryFor(method, loop.collection(), relation, depth + 1);
            }
        }
        var origins = flow.functions().origins(method, register).stream()
                .filter(o -> o.op() != Op.CONSTANT)
                .toList();
        if (origins.isEmpty()) {
            var parameter = method.parameters().indexOf(register);
            return parameter >= 0
                    ? givenBy(method, parameter, relation, depth)
                    : copiedParameter(method, register, relation, depth);
        }
        if (origins.size() != 1 || origins.get(0).op() != Op.CALL) {
            return null;
        }
        var origin = origins.get(0);
        if (flow.program()
                .supertypes(origin.receiverType())
                .contains("org.springframework.data.repository.Repository")) {
            return new Caller(method, origin);
        }
        var targets = flow.program().allTargets(origin);
        if (targets.size() == 1) {
            return returnedBy(targets.get(0), relation, depth);
        }
        // The query for an order may also have loaded what the items of the order need.
        return handsOn(origin) || of(origin) != null ? queryFor(method, origin.arg(0), relation, depth + 1) : null;
    }

    /// The query for an argument, if there is one for all callers.
    private @Nullable Caller givenBy(Method method, int parameter, DeclFact relation, int depth) {
        Caller found = null;
        for (var caller : flow.program().callers(method)) {
            var argument = caller.call().argumentFor(parameter);
            found = argument == Instruction.NONE ? null : queryFor(caller.method(), argument, relation, depth + 1);
            if (found == null || fetches(found.call(), relation)) {
                return found;
            }
        }
        return found;
    }

    private @Nullable Caller copiedParameter(Method method, int register, DeclFact relation, int depth) {
        for (var i : method.code()) {
            if (i.to() == register && (i.op() == Op.MOVE || i.op() == Op.CAST)) {
                return queryFor(method, i.arg(0), relation, depth + 1);
            }
        }
        return null;
    }

    /// Whether the call returns the same entities that it was called on.
    private static boolean handsOn(Instruction call) {
        var symbol = call.symbol();
        return symbol.startsWith("java.util.Optional#")
                || symbol.startsWith("org.springframework.data.domain.")
                || symbol.startsWith("java.util.Collection#stream(")
                || symbol.startsWith("org.springframework.data.util.Streamable#")
                || (symbol.startsWith("java.util.stream.Stream#")
                        && Set.of("filter", "sorted", "limit", "skip", "distinct", "peek")
                                .contains(call.name()));
    }

    /// The query whose result a method hands on without a look at the relation, or null. Its own transaction, if there
    /// is one, ends when it returns.
    private @Nullable Caller returnedBy(Method called, DeclFact relation, int depth) {
        Caller found = null;
        for (var i : called.code()) {
            if (i.op() == Op.CALL && (relation.equals(of(i)) || i.symbol().startsWith("org.hibernate.Hibernate#"))) {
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
    boolean fetches(Instruction query, DeclFact relation) {
        return flow.components()
                .has(
                        query.symbol(),
                        a -> a.simpleName().equals("EntityGraph")
                                || a.stringArgs().stream()
                                        .map(s -> s.toLowerCase(Locale.ROOT))
                                        .anyMatch(s -> s.contains("fetch")
                                                && s.contains(relation.name().toLowerCase(Locale.ROOT))));
    }
}
