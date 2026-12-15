package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.TimeCallFact;
import io.github.onemorelint.jakiri.semantic.Facts.TimeCallKind;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reports {@code Thread.sleep} (outside polling loops and concurrent worker tasks) and uninjected
 * wall-clock reads ({@code Instant.now()}, {@code System.currentTimeMillis()}) inside test assertions.
 */
public final class TimeInTestRule {
    private static final List<String> SLOW_SUITE_MARKERS = List.of(
            "integration", "functional", "e2e", "acceptance", "perf", "benchmark", "load", "stress", "soak", "smoke"
    );

    private TimeInTestRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("time-in-test");
        List<Finding.Item> findings = new ArrayList<>();

        for (UnitFacts u : program.facts.units()) {
            if (isSlowSuiteName(u.sourceSet()) || isSlowSuiteName(u.projectPath())) {
                continue;
            }
            for (TimeCallFact tc : u.timeCalls()) {
                Program.FileEntry fe = program.filesByPath.get(tc.file());
                if (fe != null && fe.file().isGenerated()) {
                    continue;
                }
                if (isSlowSuiteName(tc.file())) {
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
                if (tc.kind() == TimeCallKind.SLEEP
                        && (tc.inPollingLoop() || tc.inWorkerTask() || tc.inTimeoutOrNoAssertTest()
                        || (enclosing != null && enclosing.decl().isOverride()))) {
                    continue;
                }
                if (tc.kind() == TimeCallKind.WALL_CLOCK && !tc.inAssertion()) {
                    continue;
                }

                String owner = tc.fromDeclKey() != null ? tc.fromDeclKey() : tc.file();
                String fixText = tc.kind() == TimeCallKind.SLEEP
                        ? "wait on a deterministic latch, `CompletableFuture`, or polling assertion instead of sleeping"
                        : "inject a fixed `java.time.Clock` (e.g. `Clock.fixed(...)`) instead of reading the system clock";

                findings.add(new Finding.Item(
                        rule,
                        owner + "#" + tc.calleeFqName() + ":" + tc.pos().line(),
                        "test calls `" + tc.calleeFqName() + "`, tying test outcome to real wall-clock time",
                        tc.pos(),
                        List.of("direct call to `" + tc.calleeFqName() + "` inside test code"),
                        fixText,
                        "test deliberately verifies real timeout/sleep behavior — suppress with `" + rule.suppression() + "`",
                        null
                ));
            }
        }

        return findings;
    }

    private static boolean isSlowSuiteName(String text) {
        if (text == null || text.isEmpty()) return false;
        var lower = text.toLowerCase(Locale.ROOT);
        for (var marker : SLOW_SUITE_MARKERS) {
            if (lower.contains("/" + marker) || lower.contains(marker + "test")
                    || lower.contains("test" + marker) || lower.endsWith("-" + marker)) {
                return true;
            }
        }
        return false;
    }
}
