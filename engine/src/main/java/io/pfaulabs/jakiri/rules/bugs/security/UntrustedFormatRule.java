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
import java.util.Set;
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

    /// They turn all but the plainest letters into `%C3%A9`.
    private static final Pattern ENCODER = Pattern.compile(
            "java\\.net\\.URLEncoder#encode\\(.*|org\\.springframework\\.web\\.util\\.UriUtils#encode.*");

    private static final Pattern NUMBER =
            Pattern.compile("[a-z]+|java\\.lang\\.(?:Integer|Long|Short|Byte|Boolean|Double|Float)");
    /// A `%` that `replace` looks for, but neither `%20` nor `%s`.
    private static final Pattern PERCENT = Pattern.compile("(?s).*%(?![\\w$]).*");

    private static final int MAX_CALLS = 4;

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UntrustedFormatRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        var occurrences = new OccurrenceCounter();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                var format = formatOf(i);
                var origin = format == Instruction.NONE ? "" : check.originOf(method, format);
                if (!origin.isEmpty()) {
                    findings.add(check.finding(method, i, origin, occurrences));
                }
            }
        }
        return findings;
    }

    /// What the text has to do with someone else, to go behind its name, or an empty string.
    private String originOf(Method method, int format) {
        if (isMadeBy(CHAT_MESSAGE, method, format)) {
            return isEscaped(method, format) ? "" : "contains the message of the player";
        }
        if (isMadeBy(ENCODER, method, format)) {
            return isEscaped(method, format) ? "" : "contains the `%` of an encoded text";
        }
        return comesFromOutside(method, format, 0) ? "comes from a request" : "";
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

    /// Whether a request gets here with a `%` in it. If all callers have doubled it, it does not.
    private boolean comesFromOutside(Method method, int register, int depth) {
        if (!flow.taint().holds(method, register) || isEscaped(method, register)) {
            return false;
        }
        var ways = new ArrayList<Boolean>();
        for (var index = 0; index < method.parameters().size(); index++) {
            if (madeOf(method, List.of(method.parameters().get(index))).contains(register)) {
                for (var caller : flow.program().callers(method)) {
                    var argument = caller.call().argumentFor(index);
                    if (argument != Instruction.NONE && flow.taint().holds(caller.method(), argument)) {
                        ways.add(depth == MAX_CALLS || comesFromOutside(caller.method(), argument, depth + 1));
                    }
                }
            }
        }
        return ways.isEmpty() || ways.contains(true);
    }

    /// Whether the text went through a method that doubles each `%` or takes it out.
    private boolean isEscaped(Method method, int register) {
        return method.code().stream()
                .filter(i -> i.to() != Instruction.NONE)
                .filter(i -> isEscape(method, i)
                        || flow.functions().startedBy(method, i).stream()
                                .anyMatch(m -> m.code().stream().anyMatch(c -> isEscape(m, c))))
                .anyMatch(i -> madeOf(method, List.of(i.to())).contains(register));
    }

    private boolean isEscape(Method method, Instruction i) {
        var wanted = i.isCall() && i.name().startsWith("replace") && i.args().size() == 3
                ? flow.functions().origins(method, i.arg(1))
                : List.<Instruction>of();
        return wanted.stream()
                .anyMatch(o ->
                        o.op() == Op.CONSTANT && PERCENT.matcher(o.symbol()).matches());
    }

    /// Whether the text is made of the result of a call, also by a library that puts it into a template.
    private static boolean isMadeBy(Pattern source, Method method, int format) {
        var results = method.code().stream()
                .filter(i -> i.isCall() && source.matcher(i.symbol()).matches())
                .map(Instruction::to)
                .toList();
        return madeOf(method, results).contains(format);
    }

    /// Without what only counts or compares the text.
    private static Set<Integer> madeOf(Method method, List<Integer> registers) {
        return CodeFlow.madeOf(method, registers, i -> !NUMBER.matcher(i.type()).matches());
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
