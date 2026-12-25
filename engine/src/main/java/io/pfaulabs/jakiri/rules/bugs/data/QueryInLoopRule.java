package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports loops that ask the database once for each element.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class QueryInLoopRule {
    /// Steps of a stream that run a function for each element.
    private static final Set<String> EACH = Set.of(
            "allMatch",
            "anyMatch",
            "filter",
            "flatMap",
            "forEach",
            "map",
            "mapToDouble",
            "mapToInt",
            "mapToLong",
            "noneMatch",
            "peek",
            "removeIf");

    private static final int MAX_DEPTH = 2;

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;
    /// Null if Hibernate loads the relations of many entities at once.
    private final @Nullable LazyRelations relations;
    private final OccurrenceCounter occurrences = new OccurrenceCounter();
    private final Set<Integer> reported = new TreeSet<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var flow = program.flow();
        var relations = program.facts.config().stream().anyMatch(e -> e.key().endsWith("default_batch_fetch_size"))
                ? null
                : new LazyRelations(program, flow);
        for (var method : flow.reportableMethods()) {
            if (flow.components().runsPerRequest(method)) {
                new QueryInLoopRule(flow, rule, method, relations).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        for (var loop : Loop.in(method)) {
            if (!isShort(loop.collection()) && !isOfComponents(method, loop.element())) {
                checkCalls(method, loop.element(), loop.from(), loop.to(), findings);
                checkRelations(method, loop.element(), loop.from(), loop.to(), loop.collection(), null, findings);
            }
        }
        for (var i : method.code()) {
            if (i.op() == Op.CALL && EACH.contains(i.name()) && isOverMany(i) && !isShort(i.arg(0))) {
                for (var function : flow.functions().startedBy(method, i)) {
                    if (!function.parameters().isEmpty()) {
                        checkRelations(
                                function,
                                function.parameters().get(function.parameters().size() - 1),
                                0,
                                function.code().size(),
                                i.arg(0),
                                i,
                                findings);
                    }
                    if (function.parameters().size() == 1
                            && !isOfComponents(function, function.parameters().get(0))) {
                        checkCalls(
                                function,
                                function.parameters().get(0),
                                0,
                                function.code().size(),
                                findings);
                    }
                }
            }
        }
    }

    private static boolean isOverMany(Instruction call) {
        return call.symbol().startsWith("java.util.stream.")
                || call.symbol().startsWith("java.lang.Iterable#")
                || call.symbol().startsWith("java.util.Collection#");
    }

    /// Whether the loop goes over the parts of the program itself, such as all implementations of an interface.
    private boolean isOfComponents(Method in, int element) {
        return in.code().stream()
                .filter(i -> i.op() == Op.CALL && Loop.isSame(in, i.arg(0), element))
                .flatMap(i -> flow.functions().startedBy(in, i).stream())
                .anyMatch(target -> flow.components().isSingleton(target.owner()));
    }

    /// Whether the collection is written out in the code, or made of the few values of an enum.
    private boolean isShort(int collection) {
        return flow.functions().origins(method, collection).stream()
                .anyMatch(o -> o.symbol().startsWith("java.util.List#of(")
                        || o.symbol().startsWith("java.util.Set#of(")
                        || o.symbol().startsWith("java.util.Arrays#asList(")
                        || o.symbol().endsWith("#values()")
                        || (o.isCall() && !o.args().isEmpty() && o.name().equals("stream") && isShort(o.arg(0))));
    }

    /// Reports the first call of a loop that asks somebody, and counts the others.
    private void checkCalls(Method in, int element, int from, int to, List<Finding.Item> findings) {
        var dependents = Loop.dependents(in, element, from, to);
        var calls = in.code().subList(from, to).stream()
                .filter(i -> i.isCall() && i.args().stream().anyMatch(dependents::contains))
                .filter(i -> isQuery(flow.remote().way(in, Kind.DATABASE, i)))
                .toList();
        if (!calls.isEmpty() && calls.stream().allMatch(i -> reported.add(i.start()))) {
            findings.add(finding(in, calls));
        }
    }

    /// A lazy relation that a loop asks one of its elements for.
    ///
    /// @param way the calls from the loop to the getter
    private record Loaded(DeclFact relation, List<Caller> way) {}

    /// Reports the first relation that is loaded once for each entity of a list.
    private void checkRelations(
            Method in,
            int element,
            int from,
            int to,
            int collection,
            @Nullable Instruction stream,
            List<Finding.Item> findings) {
        if (relations == null) {
            return;
        }
        var loaded = loadedBy(relations, in, element, from, to, 0);
        var query = loaded == null ? null : relations.queryFor(method, collection, loaded.relation());
        if (loaded != null
                && query != null
                && !relations.fetches(query.call(), loaded.relation())
                && loaded.relation().annotations().stream()
                        .noneMatch(a -> a.simpleName().equals("BatchSize")
                                || a.simpleName().equals("Fetch"))
                && reported.add(loaded.way().get(0).call().start())) {
            // Nobody can change what a tool like MapStruct wrote, so show the place that runs it.
            var pos = stream == null || flow.isReportable(in)
                    ? flow.posOf(in, loaded.way().get(0).call())
                    : flow.posOf(method, stream);
            findings.add(relationFinding(pos, loaded, query));
        }
    }

    private @Nullable Loaded loadedBy(LazyRelations known, Method in, int element, int from, int to, int depth) {
        for (var i : in.code().subList(from, to)) {
            var relation = known.of(i);
            if (relation != null && Loop.isSame(in, i.arg(0), element) && LazyRelations.isUsed(in, i, relation)) {
                return new Loaded(relation, List.of(new Caller(in, i)));
            }
            for (var target : depth < MAX_DEPTH ? flow.functions().startedBy(in, i) : List.<Method>of()) {
                for (var parameter = 0; parameter < target.parameters().size(); parameter++) {
                    var argument = i.argumentFor(parameter);
                    if (argument != Instruction.NONE && Loop.isSame(in, argument, element)) {
                        var register = target.parameters().get(parameter);
                        var inner = loadedBy(
                                known, target, register, 0, target.code().size(), depth + 1);
                        if (inner != null) {
                            var way = new ArrayList<>(List.of(new Caller(in, i)));
                            way.addAll(inner.way());
                            return new Loaded(inner.relation(), way);
                        }
                    }
                }
            }
        }
        return null;
    }

    private Finding.Item relationFinding(Pos pos, Loaded loaded, Caller query) {
        var relation = loaded.relation();
        var evidence = new ArrayList<>(flow.describeCalls(loaded.way()));
        evidence.add("the entities come from " + flow.callName(query.call()) + flow.at(query.method(), query.call()));
        evidence.add("`" + relation.name() + "` is lazy (" + relation.pos().location()
                + "), so each entity asks the database for its own");
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + relation.key()))
                .message("this loop loads `" + relation.name() + "` with one query for each entity")
                .pos(pos)
                .evidence(evidence)
                .fix("load it with the entities (`join fetch` or `@EntityGraph`), or put `@BatchSize` on it")
                .legitIf("there are never more than a few entities — suppress with `" + rule.suppression() + "`")
                .build();
    }

    /// Whether the way leads to something that one request could have fetched for all elements. Changes rarely can.
    private static boolean isQuery(List<Caller> way) {
        return !way.isEmpty() && !Remote.isWrite(way.subList(way.size() - 1, way.size()));
    }

    private Finding.Item finding(Method in, List<Instruction> calls) {
        var call = calls.get(0);
        var way = flow.remote().way(in, Kind.DATABASE, call);
        var evidence = new ArrayList<>(flow.describeCalls(way));
        if (calls.size() > 1) {
            evidence.add(calls.size() - 1 + " more calls of the loop do the same");
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("this loop sends one query to the database for each element")
                .pos(flow.posOf(in, call))
                .evidence(evidence)
                .fix("load all of them with one query before the loop")
                .legitIf("there are never more than a few elements — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
