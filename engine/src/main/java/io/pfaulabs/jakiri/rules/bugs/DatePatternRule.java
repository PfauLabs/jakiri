package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports patterns of dates and times with a letter that means something else: `hh` for `HH`, `mm` for `MM`.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class DatePatternRule {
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

    private final Rules.Rule rule;
    private final Map<String, Finding.Item> findings = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new DatePatternRule(rule);
        var flow = program.flow();
        for (var method : flow.reportableMethods()) {
            for (var i : method.code()) {
                for (var taker : TAKES.entrySet()) {
                    if (i.symbol().startsWith(taker.getKey())
                            && taker.getValue() < i.args().size()) {
                        for (var text : flow.textsFor(method, i, i.arg(taker.getValue()))) {
                            var pos = flow.posOf(text.method(), text.at());
                            check.checkPattern(
                                    text.value(),
                                    text.method().key(),
                                    pos,
                                    pos,
                                    flow.callName(i) + " gets it" + flow.through(text),
                                    text.depth() == 0 && i.symbol().startsWith("java."));
                        }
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
