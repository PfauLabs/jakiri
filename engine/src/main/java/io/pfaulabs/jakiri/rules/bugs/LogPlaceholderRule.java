package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports log messages that have more or fewer placeholders than values.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogPlaceholderRule {
    /// Values that a JSON log gets as fields of their own, without a place in the message.
    private static final String STRUCTURED = "net.logstash.logback.";

    /// Placeholders of other formatters.
    private static final Pattern FOREIGN = Pattern.compile("\\{:[^{}]*}|%[-.\\d]*[sdf]|\\{\\d}");

    private static final Set<String> LEVELS = Set.of("trace", "debug", "info", "warn", "error", "fatal");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            new LogPlaceholderRule(flow, rule, method).check(findings);
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var occurrences = new OccurrenceCounter();
        for (var call : method.code()) {
            if (!isLogCall(call)) {
                continue;
            }
            var first =
                    call.symbol().contains("(org.slf4j.Marker") || call.symbol().contains(".Marker,") ? 2 : 1;
            var message = first < call.args().size() ? constant(call.arg(first)) : null;
            var values = message == null
                    ? null
                    : values(call.args().subList(first + 1, call.args().size()));
            if (message == null
                    || values == null
                    || values.stream().anyMatch(v -> flow.typeOf(method, v).startsWith(STRUCTURED))) {
                continue;
            }
            var placeholders = placeholders(message);
            var hasException = !values.isEmpty() && isException(values.get(values.size() - 1));
            var isRight = placeholders == values.size() || (hasException && placeholders == values.size() - 1);
            if (!isRight) {
                findings.add(finding(
                        call,
                        flow.onlyOrigin(method, call.arg(first)),
                        placeholders,
                        values.size() - (hasException ? 1 : 0),
                        occurrences));
            }
        }
    }

    private static boolean isLogCall(Instruction call) {
        return call.op() == Op.CALL
                && (call.symbol().startsWith("org.slf4j.Logger#")
                        || call.symbol().startsWith("org.apache.logging.log4j.Logger#"))
                && LEVELS.contains(call.name());
    }

    private @Nullable String constant(int register) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null) {
            return null;
        }
        if (origin.op() == Op.CONSTANT && origin.type().equals("java.lang.String")) {
            return origin.symbol();
        }
        if (origin.op() == Op.BINARY && origin.symbol().equals("+")) {
            var left = constant(origin.arg(0));
            var right = constant(origin.arg(1));
            return left == null || right == null ? null : left + right;
        }
        return null;
    }

    /// The registers of the values, also those that go into an array of variable arguments, or null if it is not
    /// known.
    private @Nullable List<Integer> values(List<Integer> args) {
        if (args.size() != 1) {
            return args;
        }
        var array = method.code().stream()
                .filter(i -> i.to() == args.get(0))
                .findFirst()
                .orElse(null);
        if (array == null || array.op() != Op.NEW_ARRAY) {
            return flow.typeOf(method, args.get(0)).endsWith("[]") ? null : args;
        }
        return array.isImplicit()
                ? method.code().stream()
                        .filter(i -> i.op() == Op.SET_ELEMENT && i.arg(0) == array.to())
                        .map(i -> i.arg(2))
                        .toList()
                : null;
    }

    private static int placeholders(String message) {
        var count = 0;
        for (var at = message.indexOf("{}"); at >= 0; at = message.indexOf("{}", at + 2)) {
            var isEscaped = at > 0 && message.charAt(at - 1) == '\\' && (at < 2 || message.charAt(at - 2) != '\\');
            count += isEscaped ? 0 : 1;
        }
        return count;
    }

    private boolean isException(int register) {
        return flow.program().isSubtype(flow.typeOf(method, register), "java.lang.Throwable");
    }

    /// Turns `{:.2f}` and `%s` into `{}`, or adds the missing `{}` at the end.
    private static Finding.Autofix correction(Pos literal, String message, int missing) {
        var others = FOREIGN.matcher(message).results().count();
        return others == missing
                ? Finding.Rewrite.of(literal, FOREIGN.pattern(), "{}")
                : Finding.Rewrite.of(literal, "\"\\z", " {}".repeat(missing) + "\"");
    }

    private Finding.Item finding(
            Instruction call,
            @Nullable Instruction origin,
            int placeholders,
            int values,
            OccurrenceCounter occurrences) {
        var isLiteral = origin != null && origin.op() == Op.CONSTANT && origin.start() >= 0;
        var text = origin == null ? flow.posOf(method, call) : flow.posOf(method, origin);
        var message = origin == null ? "" : origin.symbol();
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.name()))
                .message(
                        placeholders > values
                                ? "the log will show `{}` instead of a value"
                                : "the log will not show all the values that it gets")
                .pos(flow.posOf(method, call))
                .evidence(List.of("the message has " + placeholders + " `{}` and gets " + values
                        + (values == 1 ? " value" : " values")))
                .fix(placeholders > values ? "pass the missing value" : "add a `{}` for each value")
                .autofix(isLiteral && placeholders < values ? correction(text, message, values - placeholders) : null)
                .legitIf("the braces are part of the text — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
