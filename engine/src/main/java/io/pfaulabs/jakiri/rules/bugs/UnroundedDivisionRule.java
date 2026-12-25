package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports divisions of `BigDecimal` that throw as soon as the result has no end, as 1 / 3 does.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnroundedDivisionRule {
    private static final String DIVIDE = "java.math.BigDecimal#divide(java.math.BigDecimal)";
    private static final int MAX_STEPS = 4;

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnroundedDivisionRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                if (i.op() == Op.CALL && i.symbol().equals(DIVIDE)) {
                    var divisor = check.number(method, i.arg(1), 0);
                    if (divisor == null || !isAlwaysExact(divisor)) {
                        findings.add(check.finding(method, i, divisor, occurrences));
                    }
                }
            }
        }
        return findings;
    }

    /// Whether every number can be divided by it without a remainder that goes on forever: only 2 and 5 are its
    /// factors.
    private static boolean isAlwaysExact(BigDecimal divisor) {
        var rest = divisor.unscaledValue().abs();
        if (rest.signum() == 0) {
            return false;
        }
        for (var factor : List.of(BigInteger.TWO, BigInteger.valueOf(5))) {
            while (rest.mod(factor).signum() == 0) {
                rest = rest.divide(factor);
            }
        }
        return rest.equals(BigInteger.ONE);
    }

    /// The constant that a register holds, or null.
    private @Nullable BigDecimal number(Method method, int register, int steps) {
        return numberOf(method, flow.onlyOrigin(method, register), steps);
    }

    private @Nullable BigDecimal numberOf(Method method, @Nullable Instruction origin, int steps) {
        if (origin == null || steps > MAX_STEPS) {
            return null;
        }
        if (origin.op() == Op.CONSTANT) {
            return parse(origin.symbol());
        }
        if (origin.op() == Op.GET_FIELD) {
            if (origin.symbol().equals("java.math.BigDecimal#TEN")) {
                return BigDecimal.TEN;
            }
            if (origin.symbol().equals("java.math.BigDecimal#ONE")) {
                return BigDecimal.ONE;
            }
            var written = flow.functions().writtenTo(origin.symbol());
            // The arguments belong to the method that writes the field, so only a literal can be read here.
            return written.size() == 1 ? constantIn(origin.symbol()) : null;
        }
        var isMaking = origin.symbol().startsWith("java.math.BigDecimal#<init>(")
                || origin.symbol().startsWith("java.math.BigDecimal#valueOf(");
        return isMaking && !origin.args().isEmpty() ? number(method, origin.arg(0), steps + 1) : null;
    }

    private @Nullable BigDecimal constantIn(String field) {
        for (var writer : flow.program().methods()) {
            for (var i : writer.code()) {
                if (i.op() == Op.SET_FIELD && i.symbol().equals(field)) {
                    return number(writer, i.arg(i.args().size() - 1), 1);
                }
            }
        }
        return null;
    }

    private static @Nullable BigDecimal parse(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Finding.Item finding(
            Method method, Instruction call, @Nullable BigDecimal divisor, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key()))
                .message("this division throws `ArithmeticException` when the result has no end, as with 1 / 3")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        "`divide` without a scale or a `RoundingMode` only takes results that can be written out",
                        divisor == null
                                ? "the divisor can be any number"
                                : "the divisor is " + divisor.toPlainString()))
                .fix(
                        "say how to round: `divide(divisor, 2, RoundingMode.HALF_UP)`, or `MathContext.DECIMAL128` to keep 34 digits")
                .autofix(new Finding.Rewrite(
                        List.of(new Finding.Change(flow.posOf(method, call), "\\)\\z", ", MathContext.DECIMAL128)")),
                        List.of("java.math.MathContext")))
                .legitIf("the result always has an end — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
