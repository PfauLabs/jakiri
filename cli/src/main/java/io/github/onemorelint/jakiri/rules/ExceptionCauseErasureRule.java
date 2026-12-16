package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.CatchFact;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reports catch blocks that throw a new exception without chaining the caught cause
 * ({@code throw new ServiceException(e.getMessage())}), or pointlessly re-wrap an already-unchecked
 * exception in {@code new RuntimeException(e)}.
 */
public final class ExceptionCauseErasureRule {
    private static final Set<String> INFRA_OR_BROAD_EXCEPTIONS = Set.of(
            "java.lang.Throwable",
            "java.lang.Exception",
            "java.lang.RuntimeException",
            "java.lang.Error",
            "java.io.IOException",
            "java.io.UncheckedIOException",
            "java.lang.InterruptedException",
            "java.util.concurrent.ExecutionException",
            "java.util.concurrent.TimeoutException",
            "java.sql.SQLException",
            "java.lang.ReflectiveOperationException",
            "java.lang.NoClassDefFoundError",
            "java.lang.ClassNotFoundException"
    );

    private ExceptionCauseErasureRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("exception-cause-erasure");
        List<Finding.Item> findings = new ArrayList<>();

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (CatchFact c : u.catches()) {
                if (c.erasedThrowPos() == null) {
                    continue;
                }
                Program.FileEntry fe = program.filesByPath.get(c.pos().file());
                if (fe != null && (fe.file().isGenerated() || fe.file().isTestFile())) {
                    continue;
                }
                String owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();
                String caughtLabel = c.caughtTypes().isEmpty() ? "Exception" : String.join(" | ", c.caughtTypes());

                if (c.reWrapsUnchecked()) {
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#rewrap:" + c.erasedThrowPos().line(),
                            "catch block needlessly wraps unchecked `" + caughtLabel + "` in `RuntimeException`",
                            c.erasedThrowPos(),
                            List.of("`" + caughtLabel + "` is already unchecked; wrapping it in `new RuntimeException(" + c.varName() + ")` adds noise with no context"),
                            "rethrow `" + c.varName() + "` directly or remove the redundant `try/catch`",
                            "a boundary specifically requires a plain `RuntimeException` wrapper — suppress with `" + rule.suppression() + "`",
                            null
                    ));
                } else {
                    if (!c.erasedUsesMessage() && !isBroadOrInfraCatch(c)) {
                        continue;
                    }
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#erased:" + c.erasedThrowPos().line(),
                            "throwing `" + c.erasedThrownType() + "` without chaining caught `" + c.varName() + "` erases the stack trace",
                            c.erasedThrowPos(),
                            List.of(
                                    "caught `" + caughtLabel + " " + c.varName() + "` is not passed as the cause to `" + c.erasedThrownType() + "`",
                                    "`" + c.erasedThrownType() + "` has a constructor accepting a `Throwable` cause"
                            ),
                            "pass `" + c.varName() + "` as the cause argument when constructing `" + c.erasedThrownType() + "`",
                            "internal stack trace must deliberately be stripped at a security or API boundary — suppress with `"
                                    + rule.suppression() + "`",
                            null
                    ));
                }
            }
        }

        return findings;
    }

    private static boolean isBroadOrInfraCatch(CatchFact c) {
        if (c.varName().equals("ignored") || c.varName().equals("ignore") || c.varName().equals("_")) {
            return false;
        }
        return c.caughtTypes().stream().anyMatch(
                t -> INFRA_OR_BROAD_EXCEPTIONS.contains(t) || t.endsWith("TimeoutException")
        );
    }
}
