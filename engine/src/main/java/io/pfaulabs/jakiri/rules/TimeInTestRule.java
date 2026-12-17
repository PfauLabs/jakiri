package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports {@code Thread.sleep} (outside polling loops and concurrent worker tasks) and uninjected
 * wall-clock reads ({@code Instant.now()}, {@code System.currentTimeMillis()}) inside test assertions.
 */
@UtilityClass
public final class TimeInTestRule {
    private static final Set<String> SLOW_SUITE_MARKERS = Set.of(
            "integration", "functional", "e2e", "acceptance", "perf", "benchmark", "load", "stress", "soak", "smoke"
    );
    private static final Set<String> TEST_SUFFIX_TOKENS = Set.of("test", "tests", "it", "suite");
    private static final Set<String> STANDALONE_FILE_MARKERS = Set.of("e2e", "benchmark");

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("time-in-test");
        var eligible = new ArrayList<TimeCallFact>();

        for (UnitFacts u : program.facts.units()) {
            if (isSlowSuiteName(u.sourceSet()) || isSlowSuiteName(u.projectPath())) {
                continue;
            }
            for (var tc : u.timeCalls()) {
                var fe = program.filesByPath.get(tc.pos().file());
                if (fe != null && fe.file().isGenerated()) {
                    continue;
                }
                if (isSlowSuitePath(tc.pos().file())) {
                    continue;
                }
                DeclEntry enclosing = tc.fromDeclKey() != null ? program.declsByKey.get(tc.fromDeclKey()) : null;
                boolean inTest = u.isTest()
                        || (fe != null && fe.file().isTestFile())
                        || (enclosing != null && enclosing.decl().body() != null && enclosing.decl().body().isTestMethod());
                if (!inTest) {
                    continue;
                }
                if (enclosing != null && enclosing.decl().body() != null && enclosing.decl().body().hasClockParam()) {
                    continue;
                }
                if (tc.kind() == TimeCallKind.SLEEP && enclosing != null && enclosing.decl().isOverride()) {
                    continue;
                }
                eligible.add(tc);
            }
        }
        eligible.sort(Comparator.comparing(TimeCallFact::pos).thenComparing(TimeCallFact::calleeFqName));

        var findings = new ArrayList<Finding.Item>(eligible.size());
        var occurrences = new HashMap<String, Integer>();
        for (var tc : eligible) {
            var owner = tc.fromDeclKey() != null ? tc.fromDeclKey() : tc.pos().file();
            var baseKey = owner + "#" + tc.calleeFqName();
            var occ = occurrences.merge(baseKey, 1, Integer::sum);
            var fixText = tc.kind() == TimeCallKind.SLEEP
                    ? "wait on a deterministic latch, `CompletableFuture`, or polling assertion instead of sleeping"
                    : "inject a fixed `java.time.Clock` (e.g. `Clock.fixed(...)`) instead of reading the system clock";

            findings.add(new Finding.Item(
                    rule,
                    baseKey + "#" + occ,
                    "test calls `" + tc.calleeFqName() + "`, tying test outcome to real wall-clock time",
                    tc.pos(),
                    List.of("direct call to `" + tc.calleeFqName() + "` inside test code"),
                    fixText,
                    "test deliberately verifies real timeout/sleep behavior — suppress with `" + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    private static boolean isSlowSuiteName(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        var tokens = splitTokens(text);
        for (var token : tokens) {
            if (SLOW_SUITE_MARKERS.contains(token) || isCompoundSlowToken(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSlowSuitePath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        var normalized = path.replace('\\', '/');
        var segments = normalized.split("/");
        for (var i = 0; i < segments.length; i++) {
            var seg = segments[i];
            if (seg.isEmpty()) {
                continue;
            }
            var isFile = (i == segments.length - 1);
            if (!isFile) {
                var lowerSeg = seg.toLowerCase(Locale.ROOT);
                if (SLOW_SUITE_MARKERS.contains(lowerSeg) || hasSlowSuiteTokenPair(splitTokens(seg), true)) {
                    return true;
                }
            } else {
                var stem = seg.endsWith(".java") ? seg.substring(0, seg.length() - 5) : seg;
                if (hasSlowSuiteTokenPair(splitTokens(stem), false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasSlowSuiteTokenPair(List<String> tokens, boolean allowTrailingMarker) {
        for (var i = 0; i < tokens.size(); i++) {
            var tok = tokens.get(i);
            if (isCompoundSlowToken(tok) || STANDALONE_FILE_MARKERS.contains(tok)) {
                return true;
            }
            if (SLOW_SUITE_MARKERS.contains(tok)) {
                if (allowTrailingMarker && i == tokens.size() - 1) {
                    return true;
                }
                if (i + 1 < tokens.size() && TEST_SUFFIX_TOKENS.contains(tokens.get(i + 1))) {
                    return true;
                }
                if (i > 0 && ("test".equals(tokens.get(i - 1)) || "tests".equals(tokens.get(i - 1)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isCompoundSlowToken(String token) {
        for (var marker : SLOW_SUITE_MARKERS) {
            if (token.equals(marker + "test")
                    || token.equals(marker + "tests")
                    || token.equals("test" + marker)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitTokens(String text) {
        var tokens = new ArrayList<String>();
        var len = text.length();
        var start = -1;
        for (var i = 0; i < len; i++) {
            var c = text.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (start >= 0) {
                    tokens.add(text.substring(start, i).toLowerCase(Locale.ROOT));
                    start = -1;
                }
                continue;
            }
            if (start < 0) {
                start = i;
            } else if (Character.isUpperCase(c)) {
                var prev = text.charAt(i - 1);
                var nextIsLower = i + 1 < len && Character.isLowerCase(text.charAt(i + 1));
                if (Character.isLowerCase(prev) || (Character.isUpperCase(prev) && nextIsLower)) {
                    tokens.add(text.substring(start, i).toLowerCase(Locale.ROOT));
                    start = i;
                }
            }
        }
        if (start >= 0) {
            tokens.add(text.substring(start).toLowerCase(Locale.ROOT));
        }
        return tokens;
    }
}
