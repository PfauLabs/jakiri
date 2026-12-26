package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/// Reports changes of the database inside of a transaction that is marked as read-only.
@UtilityClass
public final class ReadOnlyWriteRule {
    private static final Set<String> TRANSACTIONAL = Set.of("org.springframework.transaction.annotation.Transactional");

    private static final String EFFECT =
            "in a read-only transaction Hibernate does not write changes, and some databases refuse them";
    private static final int MAX_EACH = 3;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        // The ways to each change, by its place.
        var ways = new TreeMap<String, List<List<Caller>>>();
        for (var method : flow.reportableMethods()) {
            var annotation = flow.components().annotation(method, TRANSACTIONAL);
            if (annotation == null
                    || annotation.settings().stream().noneMatch(ReadOnlyWriteRule::isReadOnly)
                    || method.code().stream().anyMatch(i -> i.symbol().contains(".transaction.support.Transaction"))) {
                continue;
            }
            method.code().stream()
                    .map(i -> Transactions.wayToChange(flow, method, i))
                    .filter(way -> !way.isEmpty() && !hasOwnTransaction(flow, way))
                    .findFirst()
                    .ifPresent(way -> {
                        var change = way.get(way.size() - 1);
                        ways.computeIfAbsent(
                                        change.method().key() + " "
                                                + change.call().start(),
                                        k -> new ArrayList<>())
                                .add(way);
                    });
        }
        var findings = new ArrayList<Finding.Item>();
        for (var same : ways.values()) {
            if (same.size() > MAX_EACH) {
                findings.add(shared(flow, rule, same));
            } else {
                same.forEach(way -> findings.add(finding(flow, rule, way)));
            }
        }
        return findings;
    }

    private static boolean isReadOnly(String setting) {
        return setting.replace(" ", "").equals("readOnly=true");
    }

    private static boolean hasOwnTransaction(CodeFlow flow, List<Caller> way) {
        // A call on `this` does not pass the proxy, so the annotations of the same class change nothing.
        var owner = way.get(0).method().owner();
        return way.stream()
                .skip(1)
                .anyMatch(step ->
                        !step.method().owner().equals(owner) && AfterCommitWriteRule.leaves(flow, step.method()));
    }

    /// One finding for a change that many methods lead to, which has to be corrected where it is made.
    private static Finding.Item shared(CodeFlow flow, Rules.Rule rule, List<List<Caller>> ways) {
        var way = ways.get(0);
        var change = way.get(way.size() - 1);
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("`" + flow.nameOf(way.get(0).method()) + "` and " + (ways.size() - 1)
                + " more methods with `readOnly = true` lead here");
        evidence.add(EFFECT);
        return Finding.Item.builder()
                .rule(rule)
                .key(change.method().key() + "#shared")
                .message("`" + flow.nameOf(change.method()) + "` loses its change if a read-only transaction calls it")
                .pos(flow.posOf(change.method(), change.call()))
                .evidence(evidence)
                .fix(
                        "put `@Transactional(propagation = Propagation.REQUIRES_NEW)` on the method that writes, or call it before the transaction")
                .legitIf("the change is meant to be dropped — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item finding(CodeFlow flow, Rules.Rule rule, List<Caller> way) {
        var method = way.get(0).method();
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add(EFFECT);
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + flow.nameOf(method) + "` changes the database in a read-only transaction")
                .pos(flow.posOf(method, way.get(0).call()))
                .evidence(evidence)
                .fix("put `@Transactional` without `readOnly` on the method")
                .legitIf("the change is meant to be dropped — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
