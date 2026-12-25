package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports collections in long-lived objects that requests add to and that nothing ever empties.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class GrowingCollectionRule {
    private static final Set<String> ADDS =
            Set.of("add", "addAll", "addLast", "computeIfAbsent", "merge", "offer", "compute", "put", "putIfAbsent");

    /// Calls that leave the collection as it is and give nothing away that could change it.
    private static final Set<String> READS = Set.of(
            "contains", "containsKey", "forEach", "get", "getOrDefault", "isEmpty", "stream", "toString", "indexOf");

    private record Addition(Method method, Instruction call) {}

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, List<Addition>> additions = new TreeMap<>();
    /// The fields whose collection may shrink, or that somebody else gets hold of.
    private final Set<String> others = new TreeSet<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new GrowingCollectionRule(program, program.flow(), rule);
        check.flow.program().methods().forEach(check::collect);
        var findings = new ArrayList<Finding.Item>();
        check.additions.forEach((field, places) -> {
            var place = check.others.contains(field) ? null : check.perRequest(places);
            if (place != null) {
                findings.add(check.finding(field, place));
            }
        });
        return findings;
    }

    private void collect(Method method) {
        var isMaking = method.isConstructor() || method.name().startsWith("<");
        for (var i : method.code()) {
            if (i.op() == Op.SET_FIELD && !isMaking) {
                // A new collection for the old one.
                others.add(i.symbol());
            }
            for (var position = 0; position < i.args().size(); position++) {
                var field = i.op() == Op.GET_FIELD || i.op() == Op.MOVE || i.op() == Op.CAST
                        ? null
                        : collection(method, i.arg(position));
                if (field == null || (i.op() == Op.SET_FIELD && isMaking)) {
                    continue;
                }
                if (i.op() == Op.CALL && position == 0 && ADDS.contains(i.name())) {
                    additions.computeIfAbsent(field, k -> new ArrayList<>()).add(new Addition(method, i));
                } else if (i.op() != Op.CALL || position != 0 || !READS.contains(i.name())) {
                    others.add(field);
                }
            }
        }
    }

    /// The field with a plain collection that a register was read from, if the object with the field lives on.
    private @Nullable String collection(Method method, int register) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null || origin.op() != Op.GET_FIELD) {
            return null;
        }
        var type = origin.type();
        var isCollection = type.startsWith("java.util.")
                && (type.endsWith("Map")
                        || type.endsWith("List")
                        || type.endsWith("Set")
                        || type.endsWith("Queue")
                        || type.endsWith("Deque")
                        || type.endsWith("Collection"))
                && !type.contains("Weak")
                && !type.contains("Enum");
        var field = flow.program().field(origin.symbol());
        var isShared =
                field != null && (field.isStatic() || flow.components().isSingleton(Keys.owner(origin.symbol())));
        return isCollection && isShared ? origin.symbol() : null;
    }

    private @Nullable Addition perRequest(List<Addition> places) {
        return places.stream()
                .filter(p ->
                        flow.isReportable(p.method()) && flow.components().runsPerRequest(p.method()) && isAnyValue(p))
                .findFirst()
                .orElse(null);
    }

    /// Whether there is no end to what is added: a list takes everything, a map or set the keys that a client makes up.
    private boolean isAnyValue(Addition place) {
        var call = place.call();
        if (call.args().size() < 2) {
            return false;
        }
        var type = call.detail().isEmpty() ? Keys.owner(call.symbol()) : call.detail();
        if (type.endsWith("List") || type.endsWith("Queue") || type.endsWith("Deque")) {
            var origins = flow.functions().origins(place.method(), call.arg(1));
            return origins.isEmpty() || origins.stream().anyMatch(o -> o.op() != Op.CONSTANT);
        }
        return flow.taint(() -> UntrustedText.sources(program, flow)).holds(place.method(), call.arg(1));
    }

    private Finding.Item finding(String field, Addition place) {
        var name = "`" + Keys.member(field) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(field)
                .message(name + " grows with each request until the memory is full")
                .pos(flow.posOf(place.method(), place.call()))
                .evidence(List.of(
                        "`" + flow.nameOf(place.method()) + "` adds to it and runs for each request",
                        "nothing in the program removes anything from it",
                        "`" + Program.simpleName(Keys.owner(field)) + "` lives as long as the program"))
                .fix("remove entries when they are done with, or use a cache with a limit on size or age")
                .legitIf("there are only a few different entries — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
