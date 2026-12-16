package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.CatchFact;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports catch blocks that silently swallow exceptions (empty catch, log-and-swallow, fallback
 * return without propagating) or catch {@code InterruptedException} without restoring interrupt status.
 */
public final class SilentExceptionRule {
    private SilentExceptionRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("silent-exception");
        List<Finding.Item> findings = new ArrayList<>();

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (CatchFact c : u.catches()) {
                Program.FileEntry fe = program.filesByPath.get(c.pos().file());
                if (fe != null && (fe.file().isGenerated() || fe.file().isTestFile())) {
                    continue;
                }
                if (c.inParseProbeHelper()) {
                    continue;
                }
                if (c.caughtTypes().size() == 1
                        && c.caughtTypes().get(0).equals("java.lang.CloneNotSupportedException")
                        && c.fromDeclKey() != null) {
                    var ownerDecl = program.declsByKey.get(c.fromDeclKey());
                    if (ownerDecl != null && "clone".equals(ownerDecl.decl().name())) {
                        continue;
                    }
                }
                // Respect explicit `ignored` / `ignore` variable naming ONLY when not InterruptedException
                boolean explicitlyIgnored = (c.varName().equals("ignored")
                        || c.varName().equals("ignore")
                        || c.varName().equals("_"))
                        && !c.isInterruptedException();

                String caughtLabel = c.caughtTypes().isEmpty() ? "Exception" : String.join(" | ", c.caughtTypes());
                String owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();

                if (c.isInterruptedException() && !c.rethrows() && !c.restoresInterrupt()) {
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#interrupted:" + c.pos().line(),
                            "`catch (" + caughtLabel + " " + c.varName() + ")` drops the thread interrupt status",
                            c.pos(),
                            List.of("catches `java.lang.InterruptedException` without rethrowing or calling `Thread.currentThread().interrupt()`"),
                            "call `Thread.currentThread().interrupt()` before returning, or rethrow the exception",
                            "the thread is intentionally terminating immediately and nothing checks interruption — suppress with `"
                                    + rule.suppression() + "`",
                            null
                    ));
                    continue;
                }

                if (explicitlyIgnored) {
                    continue;
                }

                if (c.isEmpty()) {
                    if (c.emptyHasIntentComment()) {
                        continue;
                    }
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#empty-catch:" + caughtLabel + ":" + c.pos().line(),
                            "empty `catch (" + caughtLabel + " " + c.varName() + ")` silently swallows the failure",
                            c.pos(),
                            List.of("catch block has no statements and does not propagate or handle `" + caughtLabel + "`"),
                            "propagate the exception, wrap it in a domain error, or handle the failure explicitly",
                            "failure is genuinely benign (e.g. best-effort cleanup) — rename the variable to `ignored` or suppress with `"
                                    + rule.suppression() + "`",
                            null
                    ));
                } else if (c.onlyLogs() && !c.inCleanupOrBoundary() && (c.printsToConsole() || !c.logsExceptionObject())) {
                    String msg = c.printsToConsole()
                            ? "`catch (" + caughtLabel + " " + c.varName() + ")` only prints to stdout/stderr and swallows the exception"
                            : "`catch (" + caughtLabel + " " + c.varName() + ")` swallows the exception and logs without passing `" + c.varName() + "` (stack trace lost)";
                    String evidence = c.printsToConsole()
                            ? "catch block only calls `printStackTrace()` / `System.err` / `System.out` and continues normally"
                            : "catch block swallows `" + caughtLabel + "` and logs without passing `" + c.varName() + "` as a throwable argument";
                    String fix = c.printsToConsole()
                            ? "rethrow or handle the failure with a structured logger instead of printing to stderr/stdout"
                            : "rethrow the failure, or pass `" + c.varName() + "` to the logger so the stack trace is preserved";
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#log-swallow:" + caughtLabel + ":" + c.pos().line(),
                            msg,
                            c.pos(),
                            List.of(evidence),
                            fix,
                            "this is a top-level boundary where a message-only log is intentional — suppress with `"
                                    + rule.suppression() + "`",
                            null
                    ));
                } else if (c.returnsFallback() && !c.hasErrorHandlerCall() && !c.hasLoggingCall()) {
                    findings.add(new Finding.Item(
                            rule,
                            owner + "#fallback-swallow:" + caughtLabel + ":" + c.pos().line(),
                            "`catch (" + caughtLabel + " " + c.varName() + ")` silently swallows the exception and returns `" + c.fallbackText() + "`",
                            c.pos(),
                            List.of("catch block turns `" + caughtLabel + "` into fallback value `" + c.fallbackText() + "` without propagating or logging"),
                            "let the exception propagate, return an explicit error result, or log the failure before falling back",
                            "returning `" + c.fallbackText() + "` silently is the documented contract for this error — suppress with `"
                                    + rule.suppression() + "`",
                            null
                    ));
                }
            }
        }

        return findings;
    }
}
