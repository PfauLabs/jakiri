package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.LockOrder;
import io.pfaulabs.deslop.jvm.flow.LockOrder.Step;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/** Reports two locks that the program takes in both orders. */
@UtilityClass
public final class LockOrderRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var conflict : new LockOrder(flow.program(), flow.locks()).conflicts()) {
            var first = conflict.first();
            var second = conflict.second();
            if (!flow.isReportable(first.method()) || !flow.isReportable(second.method())) {
                continue;
            }
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(first.held() + " " + first.taken())
                    .message("two threads can block each other for good: the locks of " + name(first.held()) + " and "
                            + name(first.taken()) + " are taken in both orders")
                    .pos(flow.posOf(first.method(), first.instruction()))
                    .evidence(List.of(describe(flow, first), describe(flow, second)))
                    .fix(
                            "take the two locks in the same order everywhere, or call the other object after releasing the lock")
                    .legitIf("the two places never run at the same time — suppress with `" + rule.suppression() + "`")
                    .build());
        }
        return findings;
    }

    private static String describe(CodeFlow flow, Step step) {
        var way = step.through().stream().map(m -> "`" + flow.nameOf(m) + "`").toList();
        return "`" + flow.nameOf(step.method()) + "` holds " + name(step.held()) + " and takes " + name(step.taken())
                + (way.isEmpty() ? "" : " through " + String.join(", ", way)) + " ("
                + flow.posOf(step.method(), step.instruction()).location() + ")";
    }

    /** {@code Bank} for the lock of an object, and {@code Bank.guard} for a lock in a field. */
    private static String name(String lock) {
        var owner = Keys.owner(lock);
        return "`" + (owner.isEmpty() ? Program.simpleName(lock) : Program.simpleName(owner) + "." + Keys.member(lock))
                + "`";
    }
}
