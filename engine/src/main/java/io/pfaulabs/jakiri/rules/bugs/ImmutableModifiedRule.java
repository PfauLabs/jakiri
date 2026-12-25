package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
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

/// Reports changes of collections that a library or another method returned as immutable.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ImmutableModifiedRule {
    /// These fail on any immutable collection.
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

    /// These do nothing to an empty collection, not even fail.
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

    /// Where the changed collection comes from if that makes the call fail.
    private @Nullable Origin immutableOrigin(Instruction call, Value collection) {
        var name = call.name();
        var isMap = CodeFlow.isMap(call.symbol());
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
            if (isChange && isSure && isMap == isMap(origin) && !isForNull(origin)) {
                return origin;
            }
        }
        return null;
    }

    /// Whether the collection is what another method returns for a parameter that is null, which it rarely is.
    private boolean isForNull(Origin origin) {
        var from = flow.program().method(origin.method());
        if (from == null || from.key().equals(method.key())) {
            return false;
        }
        for (var at = origin.at(); at >= 0; at--) {
            var i = from.code().get(at);
            if (i.op() == Op.JUMP_IF) {
                var condition = flow.onlyOrigin(from, i.arg(0));
                return condition != null
                        && condition.op() == Op.BINARY
                        && flow.functions().origins(from, condition.arg(0)).isEmpty()
                        && flow.isNull(from, condition.arg(1));
            }
        }
        return false;
    }

    /// Whether the method goes through the collection before the change, which it would not get to if that were
    /// empty.
    private boolean looksInside(Instruction change) {
        return method.code().stream()
                .anyMatch(i -> i.isCall()
                        && !i.args().isEmpty()
                        && i.arg(0) == change.arg(0)
                        && i.start() < change.start()
                        && LOOKS.contains(i.name()));
    }

    private static boolean isMap(Origin origin) {
        return CodeFlow.isMap(origin.what()) || origin.what().contains("Map(");
    }

    /// Makes the variable start with a copy, or null if the collection is in no variable of the method.
    private Finding.@Nullable Autofix copy(Instruction call) {
        var made = flow.onlyOrigin(method, call.arg(0));
        if (made == null || !made.isCall() || method.locals().stream().noneMatch(l -> l.register() == call.arg(0))) {
            return null;
        }
        var type = CodeFlow.isMap(call.symbol())
                ? "LinkedHashMap"
                : made.type().equals("java.util.Set") ? "LinkedHashSet" : "ArrayList";
        return new Finding.Rewrite(
                List.of(new Finding.Change(flow.posOf(method, made), "\\A.+\\z", "new " + type + "<>($0)")),
                List.of("java.util." + type));
    }

    private Finding.Item finding(Instruction call, Origin origin, OccurrenceCounter occurrences) {
        var maker = "`" + CodeFlow.shortName(origin.what()) + "`";
        var from = flow.program().method(origin.method());
        var evidence = new ArrayList<String>();
        evidence.add(
                "a collection from " + maker + " throws `UnsupportedOperationException` when something changes it");
        if (from != null) {
            var made = from.code().get(origin.at());
            evidence.add((from.key().equals(method.key()) ? "" : "`" + flow.nameOf(from) + "` returns one: ")
                    + maker
                    + flow.at(from, made));
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message(flow.callName(call) + " fails here, because the collection is immutable")
                .pos(flow.posOf(method, call))
                .evidence(evidence)
                .fix(
                        "copy the collection before changing it, as in `new ArrayList<>(items)`, or return one that can change")
                .autofix(copy(call))
                .legitIf("the immutable collection never gets here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
