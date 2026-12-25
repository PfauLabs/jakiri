package io.pfaulabs.jakiri.rules.bugs.security;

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
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports format strings that hold what someone outside of the program wrote.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UntrustedFormatRule {
    private static final Pattern PRINTER = Pattern.compile(
            "java\\.(?:io\\.(?:PrintStream|PrintWriter|Console)|util\\.Formatter)#(?:printf|format)\\(.*");
    /// Bukkit gives the text to `String.format`, with the name of the player and the message.
    private static final Pattern CHAT_FORMAT =
            Pattern.compile("org\\.bukkit\\.event\\.player\\.\\w*ChatEvent#setFormat\\(.*");

    private static final Pattern CHAT_MESSAGE =
            Pattern.compile("org\\.bukkit\\.event\\.player\\.\\w*ChatEvent#getMessage\\(.*");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UntrustedFormatRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        var occurrences = new OccurrenceCounter();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                var format = formatOf(i);
                if (format != Instruction.NONE && !isEscaped(method)) {
                    if (check.flow.taint().holds(method, format)) {
                        findings.add(check.finding(method, i, "comes from a request", occurrences));
                    } else if (CHAT_FORMAT.matcher(i.symbol()).matches() && holdsMessage(method, format)) {
                        findings.add(check.finding(method, i, "contains the message of the player", occurrences));
                    }
                }
            }
        }
        return findings;
    }

    /// The register that a call reads as a format string.
    private static int formatOf(Instruction i) {
        if (!i.isCall()) {
            return Instruction.NONE;
        }
        var afterLocale = i.symbol().contains("(java.util.Locale") ? 1 : 0;
        if (i.symbol().startsWith("java.lang.String#format(")) {
            return i.arg(afterLocale);
        }
        if (i.symbol().startsWith("java.lang.String#formatted(")) {
            return i.arg(0);
        }
        return PRINTER.matcher(i.symbol()).matches()
                        || CHAT_FORMAT.matcher(i.symbol()).matches()
                ? i.arg(1 + afterLocale)
                : Instruction.NONE;
    }

    /// Whether the method doubles the percent signs of a text, or takes them out.
    private static boolean isEscaped(Method method) {
        return method.code().stream()
                .filter(i -> i.isCall() && i.name().startsWith("replace"))
                .anyMatch(i -> method.code().stream()
                        .anyMatch(c -> c.op() == Op.CONSTANT
                                && c.symbol().contains("%")
                                && i.args().contains(c.to())));
    }

    /// Whether the text is made of the message, also by a library that puts it into a template.
    private static boolean holdsMessage(Method method, int format) {
        var found = CodeFlow.madeOf(
                method,
                method.code().stream()
                        .filter(i ->
                                i.isCall() && CHAT_MESSAGE.matcher(i.symbol()).matches())
                        .map(Instruction::to)
                        .toList());
        return found.contains(format);
    }

    private Finding.Item finding(Method method, Instruction call, String origin, OccurrenceCounter occurrences) {
        var name = flow.valueName(method, formatOf(call));
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("a `%` in what someone else wrote breaks this call, since it is a part of the format string")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        name + " " + origin, flow.callName(call) + " reads it as a format string, so `100%` throws"))
                .fix("pass the text as a value for a `%s`, or double each `%` in it")
                .legitIf("something has doubled each `%` before — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
