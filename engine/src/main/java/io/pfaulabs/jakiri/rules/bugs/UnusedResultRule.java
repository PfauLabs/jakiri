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
import org.jspecify.annotations.Nullable;

/// Reports calls of methods that only compute a result, where nothing uses it.
@UtilityClass
public final class UnusedResultRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var index = 0; index < method.code().size(); index++) {
                var call = method.code().get(index);
                if (call.isCall()
                        && !call.isImplicit()
                        && call.op() != Op.CALL_EXACT
                        && !isTried(method, index)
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

    /// Whether something catches what the call throws, which may be all that the call is for.
    private static boolean isTried(Method method, int index) {
        return method.regions().stream()
                .anyMatch(r -> r.from() <= index && index < r.to() && !r.types().isEmpty());
    }

    /// Whether the method makes a new value. One that hands back `this` or null does nothing yet, on purpose.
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

    /// `price = price.plus(tax)` for a variable of the type that the call returns, or null.
    private static Finding.@Nullable Autofix assignment(Method method, Instruction call, CodeFlow flow) {
        return call.op() != Op.CALL
                ? null
                : method.locals().stream()
                        .filter(l -> l.register() == call.arg(0) && l.type().equals(call.type()))
                        .findFirst()
                        .map(l -> Finding.Rewrite.of(
                                flow.posOf(method, call), "\\A(?=" + l.name() + "\\b)", l.name() + " = "))
                        .orElse(null);
    }

    private static Finding.Item finding(
            CodeFlow flow,
            Rules.Rule rule,
            Method method,
            Instruction call,
            List<Method> targets,
            OccurrenceCounter occurrences) {
        var name = flow.callName(call);
        var target = targets.get(0);
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("the result of " + name + " is lost, and the call does nothing else")
                .pos(flow.posOf(method, call))
                .evidence(List.of(name + " changes nothing, it only returns a value" + flow.at(target)))
                .fix("use the result, or remove the call")
                .autofix(assignment(method, call, flow))
                .legitIf(
                        "the call is there for something jakiri does not see, such as loading a class — suppress with `"
                                + rule.suppression() + "`")
                .build();
    }
}
