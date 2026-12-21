package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports {@code Thread.sleep} (outside polling loops and concurrent worker tasks) and uninjected
 * wall-clock reads ({@code Instant.now()}, {@code System.currentTimeMillis()}) inside test assertions.
 */
@UtilityClass
public final class TimeInTestRule {
    private static final Set<String> SLOW_SUITE_MARKERS = Set.of(
            "integration",
            "functional",
            "e2e",
            "acceptance",
            "perf",
            "benchmark",
            "benchmarks",
            "load",
            "stress",
            "soak",
            "smoke",
            "jmh",
            "jcstress",
            "gatling",
            "fuzz");
    private static final Set<String> TEST_SUFFIX_TOKENS = Set.of("test", "tests", "it", "suite");
    private static final Set<String> STANDALONE_FILE_MARKERS = Set.of("e2e", "benchmark");
    private static final Set<String> COMPOUND_SLOW_TOKENS = buildCompoundSlowTokens();

    private static Set<String> buildCompoundSlowTokens() {
        var tokens = new TreeSet<String>();
        for (var marker : SLOW_SUITE_MARKERS) {
            tokens.add(marker + "test");
            tokens.add(marker + "tests");
            tokens.add("test" + marker);
        }
        return Set.copyOf(tokens);
    }

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var eligible = new ArrayList<TimeCallFact>();

        var mainOnlyHarnessCache = new TreeMap<String, Boolean>();
        for (var u : program.facts.units()) {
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
                var enclosing = tc.fromDeclKey() != null ? program.declsByKey.get(tc.fromDeclKey()) : null;
                var inTest = u.isTest()
                        || (fe != null && fe.file().isTestFile())
                        || (enclosing != null
                                && enclosing.decl().body() != null
                                && enclosing.decl().body().isTestMethod());
                if (!inTest) {
                    continue;
                }
                if (enclosing != null) {
                    var body = enclosing.decl().body();
                    if (body != null && (body.hasClockParam() || body.isMainMethod())) {
                        continue;
                    }
                    if (isInMainOnlyTestHarness(program, enclosing, mainOnlyHarnessCache)) {
                        continue;
                    }
                    if (tc.kind() == TimeCallKind.SLEEP
                            && (enclosing.decl().isOverride() || isMethodRefOnlyHelper(program, enclosing))) {
                        continue;
                    }
                }
                eligible.add(tc);
            }
        }
        eligible.sort(Comparator.comparing(TimeCallFact::pos).thenComparing(TimeCallFact::calleeFqName));

        var findings = new ArrayList<Finding.Item>(eligible.size());
        var occurrences = new OccurrenceCounter();
        for (var tc : eligible) {
            var owner = tc.fromDeclKey() != null ? tc.fromDeclKey() : tc.pos().file();
            var baseKey = owner + "#" + tc.calleeFqName();
            var fixText = tc.kind() == TimeCallKind.SLEEP
                    ? "wait on a deterministic latch, `CompletableFuture`, or polling assertion instead of sleeping"
                    : "inject a fixed `java.time.Clock` (e.g. `Clock.fixed(...)`) instead of reading the system clock";

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(occurrences.nextKey(baseKey))
                    .message("test calls `" + tc.calleeFqName() + "`, tying test outcome to real wall-clock time")
                    .pos(tc.pos())
                    .evidence(List.of("direct call to `" + tc.calleeFqName() + "` inside test code"))
                    .fix(fixText)
                    .legitIf("test deliberately verifies real timeout/sleep behavior — suppress with `"
                            + rule.suppression() + "`")
                    .build());
        }

        return findings;
    }

    private static boolean isMethodRefOnlyHelper(Program program, Program.DeclEntry enclosing) {
        var body = enclosing.decl().body();
        if (body != null && body.isTestMethod()) {
            return false;
        }
        var refs = program.refsByTarget.get(enclosing.decl().key());
        if (refs == null || refs.isEmpty()) {
            return false;
        }
        for (var ref : refs) {
            if (ref.kind() != RefKind.METHOD_REF) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInMainOnlyTestHarness(
            Program program, Program.DeclEntry enclosing, Map<String, Boolean> cache) {
        var topOwnerKey = program.topLevelOwner(enclosing.decl().key());
        return cache.computeIfAbsent(topOwnerKey, key -> hasMainAndNoTestMethods(program, key));
    }

    private static boolean hasMainAndNoTestMethods(Program program, String topOwnerKey) {
        var directMembers = program.declsByOwner.get(topOwnerKey);
        if (directMembers == null || directMembers.isEmpty()) {
            return false;
        }
        var hasMain = false;
        var queue = new ArrayDeque<String>();
        queue.add(topOwnerKey);
        while (!queue.isEmpty()) {
            var ownerKey = queue.poll();
            var members = program.declsByOwner.get(ownerKey);
            if (members == null) {
                continue;
            }
            for (var member : members) {
                var d = member.decl();
                var body = d.body();
                if (d.kind() == DeclKind.METHOD && body != null) {
                    if (body.isTestMethod()) {
                        return false;
                    }
                    if (ownerKey.equals(topOwnerKey) && body.isMainMethod()) {
                        hasMain = true;
                    }
                } else if (Program.isTypeDecl(d.kind())) {
                    queue.add(d.key());
                }
            }
        }
        return hasMain;
    }

    private static boolean isSlowSuiteName(String text) {
        if (text.isEmpty()) {
            return false;
        }
        var tokens = splitTokens(text);
        for (var token : tokens) {
            if (SLOW_SUITE_MARKERS.contains(token) || COMPOUND_SLOW_TOKENS.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSlowSuitePath(String path) {
        if (path.isEmpty()) {
            return false;
        }
        var normalized = path.replace('\\', '/');
        var segments = normalized.split("/", -1);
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
                if (isFailsafeItClassName(stem) || hasSlowSuiteTokenPair(splitTokens(stem), false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isFailsafeItClassName(String stem) {
        var len = stem.length();
        if (len >= 3 && stem.startsWith("IT") && isAsciiUpper(stem.charAt(2))) {
            return true;
        }
        if (len >= 3 && stem.endsWith("IT") && isAsciiLowerOrDigit(stem.charAt(len - 3))) {
            return true;
        }
        return len >= 7 && stem.endsWith("ITCase") && isAsciiLowerOrDigit(stem.charAt(len - 7));
    }

    private static boolean isAsciiUpper(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean isAsciiLowerOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static boolean hasSlowSuiteTokenPair(List<String> tokens, boolean allowTrailingMarker) {
        for (var i = 0; i < tokens.size(); i++) {
            var tok = tokens.get(i);
            if (COMPOUND_SLOW_TOKENS.contains(tok) || STANDALONE_FILE_MARKERS.contains(tok)) {
                return true;
            }
            if (SLOW_SUITE_MARKERS.contains(tok)) {
                if ((allowTrailingMarker && i == tokens.size() - 1)
                        || (i + 1 < tokens.size() && TEST_SUFFIX_TOKENS.contains(tokens.get(i + 1)))
                        || (i > 0 && TEST_SUFFIX_TOKENS.contains(tokens.get(i - 1)))) {
                    return true;
                }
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
