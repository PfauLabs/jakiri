package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/// Reports changes of the database inside of a transaction that is marked as read-only.
@UtilityClass
public final class ReadOnlyWriteRule {
    private static final Set<String> TRANSACTIONAL = Set.of("org.springframework.transaction.annotation.Transactional");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            var annotation = flow.components().annotation(method, TRANSACTIONAL);
            if (annotation == null
                    || annotation.settings().stream().noneMatch(ReadOnlyWriteRule::isReadOnly)
                    || method.code().stream().anyMatch(i -> i.symbol().contains(".transaction.support.Transaction"))) {
                continue;
            }
            method.code().stream()
                    .map(i -> flow.remote().way(method, Kind.DATABASE, i))
                    .filter(way -> !way.isEmpty()
                            && Remote.isWrite(way.subList(way.size() - 1, way.size()))
                            && !hasOwnTransaction(flow, way))
                    .findFirst()
                    .ifPresent(way -> findings.add(finding(flow, rule, method, way)));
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

    private static Finding.Item finding(CodeFlow flow, Rules.Rule rule, Method method, List<Caller> way) {
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("in a read-only transaction Hibernate does not write changes, and some databases refuse them");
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
