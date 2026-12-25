package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/** Reports calls of methods that only compute a result, where nothing uses it. */
@UtilityClass
public final class UnusedResultRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var call : method.code()) {
                if (call.isCall()
                        && !call.isImplicit()
                        && call.op() != Op.CALL_EXACT
                        && !isTried(method, method.code().indexOf(call))
                        && !call.type().equals("void")
                        && method.code().stream().noneMatch(i -> i.args().contains(call.to()))) {
                    var targets = flow.program().allTargets(call);
                    if (!targets.isEmpty() && targets.stream().allMatch(t -> isComputation(flow, t))) {
                        findings.add(finding(flow, rule, method, call, targets, occurrences));
                    }
                }
            }
        }
        return findings;
    }

    /** Whether something catches what the call throws, which may be all that the call is for. */
    private static boolean isTried(Method method, int index) {
        return method.regions().stream()
                .anyMatch(r -> r.from() <= index && index < r.to() && !r.types().isEmpty());
    }

    /** Whether the method makes a new value. One that hands back {@code this} or null does nothing yet, on purpose. */
    private static boolean isComputation(CodeFlow flow, Method method) {
        // What a library asks of a method is a protocol, as with `next()` of an iterator.
        var isProtocol =
                method.overrides().stream().anyMatch(key -> flow.program().method(key) == null);
        return !isProtocol
                && flow.effects().isPure(method)
                && method.code().stream()
                        .filter(i -> i.op() == Op.RETURN && !i.args().isEmpty())
                        .anyMatch(i -> !method.parameters().contains(i.arg(0))
                                && flow.functions().origins(method, i.arg(0)).stream()
                                        .anyMatch(o -> o.op() != Op.CONSTANT));
    }

    private static Finding.Item finding(
            CodeFlow flow,
            Rules.Rule rule,
            Method method,
            Instruction call,
            List<Method> targets,
            OccurrenceCounter occurrences) {
        var name = "`" + CodeFlow.shortName(call.symbol()) + "`";
        var target = targets.get(0);
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("the result of " + name + " is lost, and the call does nothing else")
                .pos(flow.posOf(method, call))
                .evidence(List.of(name + " changes nothing, it only returns a value ("
                        + flow.posOf(target, target.start(), target.end()).location() + ")"))
                .fix("use the result, or remove the call")
                .legitIf(
                        "the call is there for something jakiri does not see, such as loading a class — suppress with `"
                                + rule.suppression() + "`")
                .build();
    }
}
