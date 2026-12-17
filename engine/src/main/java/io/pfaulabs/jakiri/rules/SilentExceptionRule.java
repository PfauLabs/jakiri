package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import lombok.experimental.UtilityClass;

/**
 * Reports catch blocks that silently swallow exceptions (empty catch, log-and-swallow, fallback
 * return without propagating) or catch {@code InterruptedException} without restoring interrupt status.
 */
@UtilityClass
public final class SilentExceptionRule {

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("silent-exception");
        var catches = new ArrayList<CatchFact>();

        for (var u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (var c : u.catches()) {
                if (program.isProductionFile(c.pos().file())) {
                    catches.add(c);
                }
            }
        }
        catches.sort(Comparator.comparing(CatchFact::pos));

        var findings = new ArrayList<Finding.Item>();
        var occurrences = new HashMap<String, Integer>();
        for (var c : catches) {
            var item = evaluateCatch(program, rule, c, occurrences);
            if (item != null) {
                findings.add(item);
            }
        }
        return findings;
    }

    private static Finding.Item evaluateCatch(
            Program program, Rules.Rule rule, CatchFact c, Map<String, Integer> occurrences
    ) {
        if (c.inParseProbeHelper() || isCloneMethodCatch(program, c)) {
            return null;
        }
        var caughtLabel = c.caughtTypes().isEmpty() ? "Exception" : String.join(" | ", c.caughtTypes());
        var varName = displayVarName(c);
        var owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();

        if (c.isInterruptedException() && !c.rethrows() && !c.restoresInterrupt()) {
            var baseKey = owner + "#interrupted";
            return new Finding.Item(
                    rule,
                    baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
                    "`catch (" + caughtLabel + " " + varName + ")` drops the thread interrupt status",
                    c.pos(),
                    List.of("catches `java.lang.InterruptedException` without rethrowing or calling `Thread.currentThread().interrupt()`"),
                    "call `Thread.currentThread().interrupt()` before returning, or rethrow the exception",
                    "the thread is intentionally terminating immediately and nothing checks interruption — suppress with `"
                            + rule.suppression() + "`",
                    null
            );
        }
        if (c.restoresInterrupt()) {
            return null;
        }
        if (isExplicitlyIgnored(c)) {
            return null;
        }
        if (c.isEmpty()) {
            if (c.emptyHasIntentComment()) {
                return null;
            }
            var baseKey = owner + "#empty-catch:" + caughtLabel;
            return new Finding.Item(
                    rule,
                    baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
                    "empty `catch (" + caughtLabel + " " + varName + ")` silently swallows the failure",
                    c.pos(),
                    List.of("catch block has no statements and does not propagate or handle `" + caughtLabel + "`"),
                    "propagate the exception, wrap it in a domain error, or handle the failure explicitly",
                    "failure is genuinely benign (e.g. best-effort cleanup) — rename the variable to `ignored` or suppress with `"
                            + rule.suppression() + "`",
                    null
            );
        }
        if (c.onlyLogs() && !c.inCleanupOrBoundary() && (c.printsToConsole() || !c.logsExceptionObject())) {
            return logSwallowFinding(rule, c, owner, caughtLabel, occurrences);
        }
        if (c.returnsFallback() && !c.hasErrorHandlerCall() && !c.hasLoggingCall()) {
            var baseKey = owner + "#fallback-swallow:" + caughtLabel;
            return new Finding.Item(
                    rule,
                    baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
                    "`catch (" + caughtLabel + " " + varName + ")` silently swallows the exception and returns `" + c.fallbackText() + "`",
                    c.pos(),
                    List.of("catch block turns `" + caughtLabel + "` into fallback value `" + c.fallbackText() + "` without propagating or logging"),
                    "let the exception propagate, return an explicit error result, or log the failure before falling back",
                    "returning `" + c.fallbackText() + "` silently is the documented contract for this error — suppress with `"
                            + rule.suppression() + "`",
                    null
            );
        }
        return null;
    }

    private static boolean isCloneMethodCatch(Program program, CatchFact c) {
        if (c.caughtTypes().size() != 1
                || !c.caughtTypes().get(0).equals("java.lang.CloneNotSupportedException")
                || c.fromDeclKey() == null) {
            return false;
        }
        var ownerDecl = program.declsByKey.get(c.fromDeclKey());
        return ownerDecl != null && "clone".equals(ownerDecl.decl().name());
    }

    private static String displayVarName(CatchFact c) {
        return c.varName() == null || c.varName().isEmpty() ? "_" : c.varName();
    }

    private static boolean isExplicitlyIgnored(CatchFact c) {
        // Respect explicit `ignored` / `ignore` / `_` (and Java 22+ unnamed catch variable) ONLY when not InterruptedException
        var name = c.varName();
        return !c.isInterruptedException()
                && (name == null || name.isEmpty()
                || name.equals("ignored") || name.equals("ignore") || name.equals("_"));
    }

    private static Finding.Item logSwallowFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, Map<String, Integer> occurrences
    ) {
        var varName = displayVarName(c);
        var msg = c.printsToConsole()
                ? "`catch (" + caughtLabel + " " + varName + ")` only prints to stdout/stderr and swallows the exception"
                : "`catch (" + caughtLabel + " " + varName + ")` swallows the exception and logs without passing `" + varName + "` (stack trace lost)";
        var evidence = c.printsToConsole()
                ? "catch block only calls `printStackTrace()` / `System.err` / `System.out` and continues normally"
                : "catch block swallows `" + caughtLabel + "` and logs without passing `" + varName + "` as a throwable argument";
        var fix = c.printsToConsole()
                ? "rethrow or handle the failure with a structured logger instead of printing to stderr/stdout"
                : "rethrow the failure, or pass `" + varName + "` to the logger so the stack trace is preserved";
        var baseKey = owner + "#log-swallow:" + caughtLabel;
        return new Finding.Item(
                rule,
                baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
                msg,
                c.pos(),
                List.of(evidence),
                fix,
                "this is a top-level boundary where a message-only log is intentional — suppress with `"
                        + rule.suppression() + "`",
                null
        );
    }
}
