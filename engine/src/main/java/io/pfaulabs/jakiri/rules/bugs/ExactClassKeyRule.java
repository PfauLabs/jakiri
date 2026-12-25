package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.TypeInfo;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Reports maps that are asked for {@code x.getClass()} while a class with an entry has a subclass without one. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ExactClassKeyRule {
    private static final Set<String> READS = Set.of("get", "getOrDefault", "containsKey", "contains");
    private static final Set<String> WRITES = Set.of("put", "putIfAbsent", "add", "of", "entry");
    private static final String GET_CLASS = "java.lang.Object#getClass()";

    private final CodeFlow flow;
    private final Rules.Rule rule;

    private record Lookup(Method method, Instruction call, String field) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new ExactClassKeyRule(program.flow(), rule);
        return check.run();
    }

    private List<Finding.Item> run() {
        var lookups = new ArrayList<Lookup>();
        Map<String, Set<String>> keys = new TreeMap<>();
        for (var method : flow.program().methods()) {
            for (var i : method.code()) {
                if (i.isCall() && i.symbol().startsWith("java.util.")) {
                    var name = CodeFlow.shortName(i.symbol());
                    name = name.substring(name.lastIndexOf('.') + 1);
                    var field = i.args().isEmpty() ? null : fieldOf(method, i.arg(0));
                    if (field != null && READS.contains(name) && i.args().size() > 1 && isGetClass(method, i.arg(1))) {
                        lookups.add(new Lookup(method, i, field));
                    }
                    if (WRITES.contains(name)) {
                        var target = field != null ? field : fieldBeingSet(method);
                        for (var arg : i.args()) {
                            var literal = target == null ? null : classLiteral(method, arg);
                            if (literal != null) {
                                keys.computeIfAbsent(target, k -> new TreeSet<>())
                                        .add(literal);
                            }
                        }
                    }
                }
            }
        }
        var findings = new ArrayList<Finding.Item>();
        var occurrences = new OccurrenceCounter();
        for (var lookup : lookups) {
            var known = keys.getOrDefault(lookup.field(), Set.of());
            if (!known.isEmpty() && flow.isReportable(lookup.method())) {
                var missing = missingSubclass(known);
                if (missing != null) {
                    findings.add(finding(lookup, missing, known, occurrences));
                }
            }
        }
        return findings;
    }

    private @Nullable String fieldOf(Method method, int register) {
        var origins = flow.functions().origins(method, register);
        return origins.size() == 1 && origins.get(0).op() == Op.GET_FIELD
                ? origins.get(0).symbol()
                : null;
    }

    /** The only field that an initializer fills, for maps written as one expression. */
    private static @Nullable String fieldBeingSet(Method method) {
        var fields = method.code().stream()
                .filter(i -> i.op() == Op.SET_FIELD)
                .map(Instruction::symbol)
                .distinct()
                .toList();
        return fields.size() == 1 ? fields.get(0) : null;
    }

    private boolean isGetClass(Method method, int register) {
        return flow.functions().origins(method, register).stream()
                .anyMatch(i -> i.symbol().equals(GET_CLASS));
    }

    private @Nullable String classLiteral(Method method, int register) {
        for (var origin : flow.functions().origins(method, register)) {
            if (origin.op() == Op.CONSTANT && origin.type().equals("java.lang.Class")) {
                return origin.symbol();
            }
        }
        return null;
    }

    /** A subclass that the program creates and that has no entry of its own, with the class that has one. */
    private @Nullable List<String> missingSubclass(Set<String> known) {
        for (var type : flow.program().types()) {
            if (isConcrete(type) && !known.contains(type.name())) {
                for (var parent : type.supertypes()) {
                    var info = flow.program().type(parent);
                    if (known.contains(parent) && info != null && !info.isInterface()) {
                        return List.of(type.name(), parent);
                    }
                }
            }
        }
        return null;
    }

    private static boolean isConcrete(TypeInfo type) {
        return type.isInProgram() && !type.isInterface();
    }

    private Finding.Item finding(
            Lookup lookup, List<String> missing, Set<String> known, OccurrenceCounter occurrences) {
        var subclass = Program.simpleName(missing.get(0));
        var parent = Program.simpleName(missing.get(1));
        var map = "`" + Keys.member(lookup.field()) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(lookup.method().key() + "#" + lookup.field()))
                .message("objects of `" + subclass + "` find nothing in " + map + ", which has an entry for `" + parent
                        + "`")
                .pos(flow.posOf(lookup.method(), lookup.call()))
                .evidence(List.of(
                        map + " has entries for " + known.size() + " classes, `" + parent
                                + "` among them, and is asked for " + "exactly `getClass()`",
                        "`" + missing.get(0) + "` extends `" + missing.get(1) + "` and has no entry"))
                .fix("look the superclasses up as well, or add an entry for `" + subclass + "`")
                .legitIf("objects of the subclass never get here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
