package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/// Reports methods that call each other in a circle and never get out of it.
@UtilityClass
public final class EndlessRecursionRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        var known = new TreeSet<String>();
        for (var method : flow.reportableMethods()) {
            var circle = flow.recursion().circle(method);
            // A method that only leads to a circle is not a part of it, and is reported by way of the others.
            if (!circle.isEmpty()
                    && isClosed(flow, circle)
                    && circle.stream().allMatch(step -> known.add(step.method().key()))) {
                findings.add(finding(flow, rule, circle));
            }
        }
        return findings;
    }

    private static boolean isClosed(CodeFlow flow, List<Caller> circle) {
        var last = circle.get(circle.size() - 1).call();
        return flow.program().allTargets(last).stream()
                .anyMatch(t -> t.key().equals(circle.get(0).method().key()));
    }

    private static Finding.Item finding(CodeFlow flow, Rules.Rule rule, List<Caller> circle) {
        var first = circle.get(0);
        return Finding.Item.builder()
                .rule(rule)
                .key(first.method().key())
                .message("`" + flow.nameOf(first.method()) + "` always ends with a `StackOverflowError`")
                .pos(flow.posOf(first.method(), first.call()))
                .evidence(flow.describeCalls(circle))
                .fix("call the method that does the work, which may be another one with the same name")
                .legitIf("one of the calls always throws — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
