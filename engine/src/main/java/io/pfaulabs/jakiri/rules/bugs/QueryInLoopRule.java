package io.pfaulabs.jakiri.rules.bugs;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports loops that ask the database or another server once for each element.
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

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;
    private final OccurrenceCounter occurrences = new OccurrenceCounter();
    private final Set<Integer> reported = new TreeSet<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var flow = program.flow();
        for (var method : flow.reportableMethods()) {
            if (flow.components().runsPerRequest(method)) {
                new QueryInLoopRule(flow, rule, method).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        for (var loop : Loop.in(method)) {
            if (!isShort(loop.collection())) {
                checkCalls(method, loop.element(), loop.from(), loop.to(), findings);
            }
        }
        for (var i : method.code()) {
            if (i.op() == Op.CALL && EACH.contains(i.name()) && isOverMany(i) && !isShort(i.arg(0))) {
                for (var function : flow.functions().startedBy(method, i)) {
                    if (function.parameters().size() == 1) {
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
        for (var kind : Kind.values()) {
            var calls = in.code().subList(from, to).stream()
                    .filter(i -> i.isCall() && i.args().stream().anyMatch(dependents::contains))
                    .filter(i -> isQuery(flow.remote().way(in, kind, i)))
                    .toList();
            if (!calls.isEmpty() && calls.stream().allMatch(i -> reported.add(i.start()))) {
                findings.add(finding(in, calls, kind));
            }
        }
    }

    /// Whether the way leads to something that one request could have fetched for all elements. Changes rarely can.
    private static boolean isQuery(List<Caller> way) {
        return !way.isEmpty() && !Remote.isWrite(way.subList(way.size() - 1, way.size()));
    }

    private Finding.Item finding(Method in, List<Instruction> calls, Kind kind) {
        var call = calls.get(0);
        var way = flow.remote().way(in, kind, call);
        var isDatabase = kind == Kind.DATABASE;
        var evidence = new ArrayList<>(flow.describeCalls(way));
        if (calls.size() > 1) {
            evidence.add(calls.size() - 1 + " more calls of the loop do the same");
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message(
                        isDatabase
                                ? "this loop sends one query to the database for each element"
                                : "this loop waits for another server once for each element")
                .pos(flow.posOf(in, call))
                .evidence(evidence)
                .fix(
                        isDatabase
                                ? "load all of them with one query before the loop"
                                : "ask for all of them in one request, or send the requests at the same time")
                .legitIf("there are never more than a few elements — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
