package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Origin;
import io.pfaulabs.deslop.jvm.flow.Value;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Reports changes of collections that a library or another method returned as immutable. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ImmutableModifiedRule {
    /** These fail on any immutable collection. */
    private static final Set<String> ADDS = Set.of(
            "add",
            "addAll",
            "addFirst",
            "addLast",
            "compute",
            "computeIfAbsent",
            "merge",
            "put",
            "putAll",
            "putIfAbsent",
            "set");

    /** These do nothing to an empty collection, not even fail. */
    private static final Set<String> REMOVES = Set.of(
            "clear",
            "computeIfPresent",
            "remove",
            "removeAll",
            "removeFirst",
            "removeIf",
            "removeLast",
            "replaceAll",
            "retainAll",
            "sort");

    private static final Set<String> LOOKS = Set.of("entrySet", "get", "iterator", "keySet", "size", "values");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            new ImmutableModifiedRule(flow, rule, method).check(findings);
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var byPlace = new TreeMap<Integer, Finding.Item>();
        var occurrences = new OccurrenceCounter();
        flow.summaries().valuesOf(method).forEach((index, call, state) -> {
            if (!call.isCall() || call.args().isEmpty() || !call.symbol().startsWith("java.util.")) {
                return;
            }
            var origin = immutableOrigin(call, state.get(call.arg(0)));
            if (origin != null) {
                byPlace.computeIfAbsent(call.start(), k -> finding(call, origin, occurrences));
            }
        });
        findings.addAll(byPlace.values());
    }

    /** Where the changed collection comes from if that makes the call fail. */
    private @Nullable Origin immutableOrigin(Instruction call, Value collection) {
        var name = call.symbol()
                .substring(call.symbol().indexOf('#') + 1, call.symbol().indexOf('('));
        var isMap = call.symbol().startsWith("java.util.Map#") || call.symbol().contains("Map#");
        for (var origin : collection.origins()) {
            var isEmpty = origin.kind() == Origin.Kind.IMMUTABLE_EMPTY;
            if (!isEmpty && origin.kind() != Origin.Kind.IMMUTABLE) {
                continue;
            }
            var isChange = ADDS.contains(name) || (!isEmpty && REMOVES.contains(name));
            if (isEmpty && looksInside(call)) {
                continue;
            }
            // Next to other origins in the same method, the code may well know which one it has.
            var isSure = collection.origins().size() == 1 || !origin.method().equals(method.key());
            if (isChange && isSure && isMap == isMap(origin)) {
                return origin;
            }
        }
        return null;
    }

    /** Whether the method goes through the collection before the change, which it would not get to if that were empty. */
    private boolean looksInside(Instruction change) {
        return method.code().stream()
                .anyMatch(i -> i.isCall()
                        && !i.args().isEmpty()
                        && i.arg(0) == change.arg(0)
                        && i.start() < change.start()
                        && LOOKS.contains(i.name()));
    }

    private static boolean isMap(Origin origin) {
        return origin.what().startsWith("java.util.Map#") || origin.what().contains("Map(");
    }

    private Finding.Item finding(Instruction call, Origin origin, OccurrenceCounter occurrences) {
        var maker = "`" + CodeFlow.shortName(origin.what()) + "`";
        var from = flow.program().method(origin.method());
        var evidence = new ArrayList<String>();
        evidence.add(
                "a collection from " + maker + " throws `UnsupportedOperationException` when something changes it");
        if (from != null) {
            var made = from.code().get(origin.at());
            evidence.add((from.key().equals(method.key()) ? "" : "`" + flow.nameOf(from) + "` returns one: ") + maker
                    + " (" + flow.posOf(from, made).location() + ")");
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("`" + CodeFlow.shortName(call.symbol()) + "` fails here, because the collection is immutable")
                .pos(flow.posOf(method, call))
                .evidence(evidence)
                .fix(
                        "copy the collection before changing it, as in `new ArrayList<>(items)`, or return one that can change")
                .legitIf("the immutable collection never gets here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
