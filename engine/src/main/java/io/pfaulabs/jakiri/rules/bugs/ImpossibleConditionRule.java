package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Range;
import io.pfaulabs.deslop.jvm.flow.Registers;
import io.pfaulabs.deslop.jvm.flow.Truth;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports conditions that come out the same way each time, so that a branch never runs.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ImpossibleConditionRule {
    /// What a condition comes to, and why, in all the copies that the code of a `finally` has.
    private record Outcome(Instruction jump, Truth truth, List<String> reasons) {
        Outcome and(Outcome other) {
            return truth == other.truth ? this : new Outcome(jump, Truth.UNKNOWN, List.of());
        }
    }

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            new ImpossibleConditionRule(flow, rule, method).check(findings);
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var outcomes = new TreeMap<Integer, Outcome>();
        flow.summaries().valuesOf(method).forEach((index, jump, state) -> {
            if (jump.op() == Op.JUMP_IF && !jump.isImplicit()) {
                var truth = state.get(jump.arg(0)).truth();
                if (isRangeCheck(jump) || (truth == Truth.YES && (isLastOfSeveral(jump) || isOfLoop(jump, index)))) {
                    truth = Truth.UNKNOWN;
                }
                var reasons = truth == Truth.UNKNOWN ? null : reasons(jump, index, state);
                var outcome = new Outcome(
                        jump, reasons == null ? Truth.UNKNOWN : truth, reasons == null ? List.of() : reasons);
                outcomes.merge(jump.start(), outcome, Outcome::and);
            }
        });
        var occurrences = new OccurrenceCounter();
        for (var outcome : outcomes.values()) {
            if (outcome.truth() != Truth.UNKNOWN) {
                findings.add(finding(outcome, occurrences));
            }
        }
    }

    private Finding.Item finding(Outcome outcome, OccurrenceCounter occurrences) {
        var isTrue = outcome.truth() == Truth.YES;
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key()))
                .message(isTrue ? "this condition is always true" : "this condition is never true")
                .pos(flow.posOf(method, outcome.jump()))
                .evidence(outcome.reasons())
                .fix("check whether the condition was meant to test something else; if not, remove it"
                        + (isTrue ? "" : " with the code that never runs"))
                .legitIf("the condition guards against a later change of the code — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }

    /// Whether a loop repeats the condition, though it always ends in another way.
    private boolean isOfLoop(Instruction jump, int index) {
        var code = method.code();
        return code.subList(index + 1, code.size()).stream()
                .filter(i -> i.op() == Op.JUMP && i.target() <= index)
                .anyMatch(i -> code.subList(i.target(), index).stream()
                        .allMatch(c -> c.start() == Instruction.NONE || c.start() >= jump.start()));
    }

    /// Whether the condition is the needless half of a check such as `i < 0 || i >= size` or `c >= 0 && c < 128`.
    private boolean isRangeCheck(Instruction jump) {
        var condition = flow.onlyOrigin(method, jump.arg(0));
        return condition != null
                && Set.of("<", ">=").contains(condition.symbol())
                && Objects.equals(constantName(condition.arg(1)), "0")
                && isHalfWithNext(jump);
    }

    /// Whether the next condition tests the same value, and both lead to the same place, as the halves of `||` do.
    private boolean isHalfWithNext(Instruction jump) {
        var code = method.code();
        var at = code.indexOf(jump);
        for (var next = at + 1; next < code.size(); next++) {
            if (code.get(next).op() == Op.JUMP_IF) {
                return comparesSame(jump, code.get(next)) && !Collections.disjoint(successors(at), successors(next));
            }
        }
        return false;
    }

    private Set<Integer> successors(int jump) {
        var result = new TreeSet<Integer>();
        for (var at : List.of(jump + 1, method.code().get(jump).target())) {
            int place = at;
            for (var steps = 0; steps < method.code().size() && isJump(place); steps++) {
                place = method.code().get(place).target();
            }
            result.add(place);
        }
        return result;
    }

    private boolean isJump(int at) {
        return at < method.code().size() && method.code().get(at).op() == Op.JUMP;
    }

    private boolean comparesSame(Instruction jump, Instruction other) {
        var tested = comparedValue(jump);
        var parameter = comparedParameter(jump);
        return (tested != null && tested.equals(comparedValue(other)))
                || (parameter >= 0 && parameter == comparedParameter(other));
    }

    /// The number of the parameter on the left side of a comparison, or -1.
    private int comparedParameter(Instruction jump) {
        var condition = flow.onlyOrigin(method, jump.arg(0));
        return condition == null || condition.op() != Op.BINARY ? -1 : CodeFlow.parameterIn(method, condition.arg(0));
    }

    /// Whether the code has compared the same value before: spelling out the last case that is left is good style.
    private boolean isLastOfSeveral(Instruction jump) {
        var tested = comparedValue(jump);
        return tested != null
                && method.code().stream()
                        .anyMatch(i ->
                                i.op() == Op.JUMP_IF && i.start() < jump.start() && tested.equals(comparedValue(i)));
    }

    /// The registers behind the left side of a comparison.
    private @Nullable List<Instruction> comparedValue(Instruction jump) {
        var condition = flow.onlyOrigin(method, jump.arg(0));
        if (condition == null || condition.op() != Op.BINARY) {
            return null;
        }
        var value = flow.functions().origins(method, condition.arg(0));
        return value.isEmpty() ? null : value;
    }

    /// Why the condition is what it is, or null if saying so would help nobody.
    private @Nullable List<String> reasons(Instruction jump, int index, Registers state) {
        var condition = flow.onlyOrigin(method, jump.arg(0));
        if (condition == null) {
            return null;
        }
        return switch (condition.op()) {
            case IS_INSTANCE -> instance(condition, index, state);
            case BINARY -> comparison(condition, index, state);
            default -> null;
        };
    }

    private @Nullable List<String> instance(Instruction test, int index, Registers state) {
        var value = state.get(test.arg(0));
        var name = flow.valueName(method, test.arg(0));
        var type = "`" + Program.simpleName(test.type()) + "`";
        for (var known : value.notTypes()) {
            if (flow.program().isSubtype(test.type(), known)) {
                var reason = known.equals(test.type())
                        ? name + " is no " + type + " here"
                        : name + " is no `" + Program.simpleName(known) + "` here, and " + type + " is one";
                return withEarlierCheck(
                        reason, index, i -> i.op() == Op.IS_INSTANCE && i.type().equals(known));
            }
        }
        // The test is mostly there to name the value by its own type.
        return null;
    }

    private @Nullable List<String> comparison(Instruction comparison, int index, Registers state) {
        var left = comparison.arg(0);
        var right = comparison.arg(1);
        if (flow.isNull(method, left) || flow.isNull(method, right)) {
            return null;
        }
        var constant = constantName(right);
        var tested = constant == null ? right : left;
        var other = constant == null ? constantName(left) : constant;
        if (other == null || constantName(tested) != null) {
            return null;
        }
        var value = state.get(tested);
        var name = flow.valueName(method, tested);
        var range = value.range();
        if (range != null) {
            return List.of(name + " is " + describe(range) + " here");
        }
        var constants = value.constants();
        if (constants != null) {
            return List.of(name + " can only be "
                    + String.join(
                            " or ",
                            constants.stream()
                                    .map(ImpossibleConditionRule::shortConstant)
                                    .toList()) + " here");
        }
        return withEarlierCheck(
                name + " cannot be `" + other + "` here",
                index,
                i -> i.op() == Op.BINARY
                        && i.args().stream().anyMatch(a -> other.equals(constantName(a)))
                        && i.args().stream()
                                .anyMatch(a -> flow.valueName(method, a).equals(name)));
    }

    private List<String> withEarlierCheck(String reason, int before, Predicate<Instruction> isSame) {
        for (var i = 0; i < before - 1; i++) {
            var instruction = method.code().get(i);
            if (isSame.test(instruction)
                    && instruction.start() >= 0
                    && instruction.start() != method.code().get(before - 1).start()) {
                return List.of(reason, "checked before" + flow.at(method, instruction));
            }
        }
        return List.of(reason);
    }

    private static String shortConstant(String constant) {
        return constant.startsWith("\"") ? "`" + constant + "\"`" : "`" + Keys.member(constant) + "`";
    }

    private static String describe(Range range) {
        if (range.isSingle()) {
            return "always " + range.min();
        }
        if (range.min() > Integer.MIN_VALUE && range.max() < Integer.MAX_VALUE) {
            return "always from " + range.min() + " to " + range.max();
        }
        return range.min() > Integer.MIN_VALUE ? "never less than " + range.min() : "never more than " + range.max();
    }

    /// The text of a literal, or the name of a constant, in a register that holds nothing else.
    private @Nullable String constantName(int register) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null) {
            return null;
        }
        if (origin.op() == Op.CONSTANT) {
            return origin.symbol();
        }
        var field = origin.op() == Op.GET_FIELD ? flow.program().field(origin.symbol()) : null;
        return field != null && field.isStatic() && field.isFinal() ? Keys.member(origin.symbol()) : null;
    }
}
