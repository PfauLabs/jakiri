package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports comparators that call one of two equal elements bigger, which makes sorting fail now and then.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class NeverEqualComparatorRule {
    private static final String COMPARE = "java.util.Comparator#compare(";
    private static final String COMPARE_TO = "java.lang.Comparable#compareTo(";

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new NeverEqualComparatorRule(program.flow(), rule);
        var comparators = new TreeSet<String>();
        for (var method : check.flow.program().methods()) {
            if (method.overrides().stream().anyMatch(k -> k.startsWith(COMPARE) || k.startsWith(COMPARE_TO))) {
                comparators.add(method.key());
            }
            method.code().stream()
                    .filter(i -> i.op() == Op.LAMBDA && i.type().equals("java.util.Comparator"))
                    .forEach(i -> comparators.add(i.symbol()));
        }
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (comparators.contains(method.key()) && check.isNeverEqual(method)) {
                findings.add(check.finding(method));
            }
        }
        return findings;
    }

    private boolean isNeverEqual(Method method) {
        var results = new TreeSet<String>();
        for (var i : method.code()) {
            if (i.op() == Op.RETURN && !i.args().isEmpty()) {
                var origins = flow.functions().origins(method, i.arg(0));
                if (origins.isEmpty()) {
                    return false;
                }
                for (var origin : origins) {
                    var isMinus = origin.op() == Op.UNARY && origin.symbol().equals("-");
                    var number = isMinus ? flow.onlyOrigin(method, origin.arg(0)) : origin;
                    if (number == null || number.op() != Op.CONSTANT) {
                        return false;
                    }
                    results.add((isMinus ? "-" : "") + number.symbol());
                }
            }
        }
        return results.size() > 1 && !results.contains("0") && results.containsAll(Set.of("1", "-1"));
    }

    private Finding.Item finding(Method method) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("this comparison never says that two elements are equal")
                .pos(flow.posOf(method, method.start(), method.end()))
                .evidence(
                        List.of(
                                "it returns 1 or -1, and never 0",
                                "sorting may throw `IllegalArgumentException: Comparison method violates its general contract!`, and a `TreeMap` does not find its keys"))
                .fix("return 0 for equal elements, best with `Integer.compare` or `Comparator.comparing`")
                .legitIf("no two elements are ever equal — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
