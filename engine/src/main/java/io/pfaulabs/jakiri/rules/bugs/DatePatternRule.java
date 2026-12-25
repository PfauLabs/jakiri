package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports patterns of dates and times with a letter that means something else: `hh` for `HH`, `mm` for `MM`.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class DatePatternRule {
    private static final int MAX_CALLS = 3;

    /// Calls that take a pattern, by the start of their keys, with the number of the argument.
    private static final Map<String, Integer> TAKES = Map.of(
            "java.text.SimpleDateFormat#<init>(java.lang.String", 0,
            "java.text.SimpleDateFormat#applyPattern(", 1,
            "java.time.format.DateTimeFormatter#ofPattern(", 0,
            "java.time.format.DateTimeFormatterBuilder#appendPattern(", 1,
            "org.apache.commons.lang3.time.DateFormatUtils#format(", 1,
            "org.apache.commons.lang3.time.FastDateFormat#getInstance(java.lang.String", 0,
            "org.joda.time.format.DateTimeFormat#forPattern(", 0,
            "cn.hutool.core.date.DateUtil#format(", 1);

    private static final Set<String> ANNOTATIONS = Set.of(
            "com.fasterxml.jackson.annotation.JsonFormat",
            "org.springframework.format.annotation.DateTimeFormat",
            "com.alibaba.excel.annotation.format.DateTimeFormat");

    private static final Pattern QUOTED = Pattern.compile("'[^']*'");

    /// A letter in the wrong place.
    ///
    /// @param text the letters that are wrong
    /// @param wanted what was meant
    private record Mistake(String text, String wanted, String meaning, Pattern place) {}

    private static final List<Mistake> MISTAKES = List.of(
            new Mistake(
                    "hh",
                    "HH",
                    "`hh` only goes to 12, and without `a` nobody can tell 3 in the afternoon from 3 at night",
                    Pattern.compile("(?<!h)hh(?!h)(?!.*a)(?<!a.{0,20})")),
            new Mistake(
                    "mm",
                    "MM",
                    "`mm` are the minutes, not the month",
                    Pattern.compile("(?<=[yu]{2}[-/._年]?)mm(?!m)|(?<=dd[-/._]?)mm(?=[-/._]?[yu]{2})")),
            new Mistake("MM", "mm", "`MM` is the month, not the minutes", Pattern.compile("(?<=[Hhk][:时]?)MM(?!M)")),
            new Mistake(
                    "SS",
                    "ss",
                    "`SS` are fractions of a second, not the seconds",
                    Pattern.compile("(?<=mm[:分]?)SS(?!S)")),
            new Mistake(
                    "YYYY",
                    "yyyy",
                    "`YYYY` is the year that the week belongs to, which is another one around New Year",
                    Pattern.compile("YYYY(?!.*w)")),
            new Mistake(
                    "DD", "dd", "`DD` is the day of the year, not of the month", Pattern.compile("(?<=M.?)DD(?!D)")));

    /// Error Prone knows these two when the pattern stands right in the call.
    private static final Set<String> KNOWN_IN_JAVA = Set.of("YYYY", "DD");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, Finding.Item> findings = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new DatePatternRule(program.flow(), rule);
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                for (var taker : TAKES.entrySet()) {
                    if (i.symbol().startsWith(taker.getKey())
                            && taker.getValue() < i.args().size()) {
                        check.follow(method, i.arg(taker.getValue()), i, i, 0, new TreeSet<>());
                    }
                }
            }
        }
        for (var entry : program.prodDecls) {
            for (var annotation : entry.decl().annotations()) {
                if (ANNOTATIONS.contains(annotation.fqName())) {
                    for (var pattern : annotation.stringArgs()) {
                        check.checkPattern(
                                pattern,
                                entry.decl().key(),
                                entry.decl().pos(),
                                entry.decl().declPos(),
                                "`@" + annotation.simpleName() + "` of `"
                                        + entry.decl().name() + "` uses it",
                                false);
                    }
                }
            }
        }
        return List.copyOf(check.findings.values());
    }

    /// Goes back from the call that takes a pattern to the places where it is written out.
    private void follow(Method method, int register, Instruction taker, Instruction user, int depth, Set<String> seen) {
        if (depth > MAX_CALLS || !seen.add(method.key() + " " + register)) {
            return;
        }
        var isDirect = depth == 0 && user.symbol().startsWith("java.");
        for (var origin : flow.functions().origins(method, register)) {
            if (origin.op() == Op.CONSTANT && origin.type().equals("java.lang.String")) {
                var pos = flow.posOf(method, origin);
                checkPattern(
                        origin.symbol(),
                        method.key(),
                        pos,
                        pos,
                        flow.callName(taker) + " gets it" + (depth == 0 ? "" : " through " + flow.callName(user)),
                        isDirect);
            } else if (origin.op() == Op.GET_FIELD) {
                for (var writer : flow.program().methods()) {
                    for (var i : writer.code()) {
                        if (i.op() == Op.SET_FIELD && i.symbol().equals(origin.symbol())) {
                            follow(writer, i.arg(i.args().size() - 1), taker, user, depth + 1, seen);
                        }
                    }
                }
            }
        }
        var parameter = parameter(method, register);
        if (parameter >= 0) {
            for (var caller : flow.program().callers(method)) {
                var argument = caller.call().argumentFor(parameter);
                if (argument != Instruction.NONE && flow.isReportable(caller.method())) {
                    follow(caller.method(), argument, taker, caller.call(), depth + 1, seen);
                }
            }
        }
    }

    private static int parameter(Method method, int register) {
        var at = method.parameters().indexOf(register);
        return at >= 0
                ? at
                : method.code().stream()
                        .filter(i -> i.to() == register && i.op() == Op.MOVE)
                        .mapToInt(i -> method.parameters().indexOf(i.arg(0)))
                        .max()
                        .orElse(-1);
    }

    private void checkPattern(String pattern, String key, Pos pos, Pos whole, String user, boolean isKnown) {
        var mistake = mistakeIn(pattern);
        if (mistake == null || (isKnown && KNOWN_IN_JAVA.contains(mistake.text()))) {
            return;
        }
        findings.putIfAbsent(key + "#" + pattern, finding(pattern, mistake, key, pos, whole, user));
    }

    private static @Nullable Mistake mistakeIn(String pattern) {
        var plain = QUOTED.matcher(pattern).replaceAll(m -> " ".repeat(m.group().length()));
        return MISTAKES.stream()
                .filter(m -> m.place().matcher(plain).find())
                .findFirst()
                .orElse(null);
    }

    private Finding.Item finding(String pattern, Mistake mistake, String key, Pos pos, Pos whole, String user) {
        var corrected = mistake.place().matcher(pattern).replaceFirst(mistake.wanted());
        return Finding.Item.builder()
                .rule(rule)
                .key(key + "#" + pattern)
                .message("`" + pattern + "` writes the wrong "
                        + (mistake.text().startsWith("Y") ? "year" : "date or time"))
                .pos(pos)
                .evidence(List.of(mistake.meaning(), user))
                .fix("write `" + corrected + "`")
                .autofix(Finding.Rewrite.of(whole, Pattern.quote("\"" + pattern + "\""), "\"" + corrected + "\""))
                .legitIf("another program expects exactly this — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
