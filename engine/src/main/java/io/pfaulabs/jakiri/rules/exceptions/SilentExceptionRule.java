package io.pfaulabs.jakiri.rules.exceptions;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Reports catch blocks that silently swallow exceptions (empty catch, log-and-swallow, fallback
/// return without propagating) or catch `InterruptedException` without restoring interrupt status.
@UtilityClass
public final class SilentExceptionRule {
    private static final Set<String> BROAD_EXCEPTIONS =
            Set.of("java.lang.Exception", "java.lang.RuntimeException", "java.lang.Throwable", "java.lang.Error");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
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
        var occurrences = new OccurrenceCounter();
        var loops = new StoppableLoops(program.flow());
        var signals = new StopSignals(program.flow());
        for (var c : catches) {
            var item = evaluateCatch(program, rule, c, loops, signals, occurrences);
            if (item != null) {
                findings.add(item);
            }
        }
        return findings;
    }

    private static Finding.@Nullable Item evaluateCatch(
            Program program,
            Rules.Rule rule,
            CatchFact c,
            StoppableLoops loops,
            StopSignals signals,
            OccurrenceCounter occurrences) {
        if (c.inParseProbeHelper() || isCloneMethodCatch(program, c)) {
            return null;
        }
        var caughtLabel = c.caughtLabel();
        var owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();

        if (c.isInterruptedException() && !c.rethrows() && !c.restoresInterrupt()) {
            var isHandedOn = c.hasErrorHandlerCall() || c.logsExceptionObject();
            if (loops.isAround(c) || (isHandedOn && signals.endsThread(c))) {
                return null;
            }
            return interruptedFinding(rule, c, owner, caughtLabel, occurrences);
        }
        if (c.restoresInterrupt() || (!c.isInterruptedException() && c.isIgnoredVarName())) {
            return null;
        }
        if (c.isEmpty()) {
            return (c.emptyHasIntentComment() || c.inPureCleanup())
                    ? null
                    : emptyCatchFinding(rule, c, owner, caughtLabel, occurrences);
        }
        if (c.onlyLogs() && !c.inCleanupOrBoundary() && (c.printsToConsole() || !c.logsExceptionObject())) {
            return logSwallowFinding(rule, c, owner, caughtLabel, occurrences);
        }
        if (c.returnsFallback() && !c.hasErrorHandlerCall()) {
            if (!c.hasLoggingCall()) {
                if ((c.printsToConsole() && c.inCleanupOrBoundary()) || signals.wakesAgain(c)) {
                    return null;
                }
                return fallbackSwallowFinding(rule, c, owner, caughtLabel, occurrences);
            }
            if (!c.logsExceptionObject() && !c.inCleanupOrBoundary() && catchesBroadException(c)) {
                return logFallbackSwallowFinding(rule, c, owner, caughtLabel, occurrences);
            }
        }
        return null;
    }

    private static boolean catchesBroadException(CatchFact c) {
        for (var type : c.caughtTypes()) {
            if (BROAD_EXCEPTIONS.contains(type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCloneMethodCatch(Program program, CatchFact c) {
        if (c.caughtTypes().size() != 1
                || !c.caughtTypes().getFirst().equals("java.lang.CloneNotSupportedException")
                || c.fromDeclKey() == null) {
            return false;
        }
        var ownerDecl = program.declsByKey.get(c.fromDeclKey());
        return ownerDecl != null && ownerDecl.decl().name().equals("clone");
    }

    private static Finding.Item interruptedFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(owner + "#interrupted"))
                .message("`catch (" + caughtLabel + " " + c.varName() + ")` drops the thread interrupt status")
                .pos(c.pos())
                .evidence(
                        List.of(
                                "catches `java.lang.InterruptedException` without rethrowing or calling `Thread.currentThread().interrupt()`"))
                .fix("call `Thread.currentThread().interrupt()` before returning, or rethrow the exception")
                .legitIf(
                        "the thread is intentionally terminating immediately and nothing checks interruption — suppress with `"
                                + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item emptyCatchFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(owner + "#empty-catch:" + caughtLabel))
                .message("empty `catch (" + caughtLabel + " " + c.varName() + ")` silently swallows the failure")
                .pos(c.pos())
                .evidence(
                        List.of("catch block has no statements and does not propagate or handle `" + caughtLabel + "`"))
                .fix("propagate the exception, wrap it in a domain error, or handle the failure explicitly")
                .legitIf(
                        "failure is genuinely benign (e.g. best-effort cleanup) — rename the variable to `ignored` or suppress with `"
                                + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item logSwallowFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, OccurrenceCounter occurrences) {
        var msg = c.printsToConsole()
                ? "`catch (" + caughtLabel + " " + c.varName()
                        + ")` only prints to stdout/stderr and swallows the exception"
                : "`catch (" + caughtLabel + " " + c.varName() + ")` swallows the exception and logs without passing `"
                        + c.varName() + "` (stack trace lost)";
        var evidence = c.printsToConsole()
                ? "catch block only calls `printStackTrace()` / `System.err` / `System.out` and continues normally"
                : "catch block swallows `" + caughtLabel + "` and logs without passing `" + c.varName()
                        + "` as a throwable argument";
        var fix = c.printsToConsole()
                ? "rethrow or handle the failure with a structured logger instead of printing to stderr/stdout"
                : "rethrow the failure, or pass `" + c.varName() + "` to the logger so the stack trace is preserved";
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(owner + "#log-swallow:" + caughtLabel))
                .message(msg)
                .pos(c.pos())
                .evidence(List.of(evidence))
                .fix(fix)
                .legitIf("this is a top-level boundary where a message-only log is intentional — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item logFallbackSwallowFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(owner + "#log-swallow:" + caughtLabel))
                .message("`catch (" + caughtLabel + " " + c.varName() + ")` logs without passing `" + c.varName()
                        + "` (stack trace lost) and returns `" + c.fallbackText() + "`")
                .pos(c.pos())
                .evidence(List.of("catch block turns `" + caughtLabel + "` into fallback value `" + c.fallbackText()
                        + "` while logging without passing `" + c.varName() + "` as a throwable argument"))
                .fix("rethrow the failure, or pass `" + c.varName()
                        + "` to the logger so the stack trace is preserved before returning `" + c.fallbackText() + "`")
                .legitIf("returning `" + c.fallbackText() + "` with a message-only log is intentional — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item fallbackSwallowFinding(
            Rules.Rule rule, CatchFact c, String owner, String caughtLabel, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(owner + "#fallback-swallow:" + caughtLabel))
                .message("`catch (" + caughtLabel + " " + c.varName()
                        + ")` silently swallows the exception and returns `" + c.fallbackText() + "`")
                .pos(c.pos())
                .evidence(List.of("catch block turns `" + caughtLabel + "` into fallback value `" + c.fallbackText()
                        + "` without propagating or logging"))
                .fix(
                        "let the exception propagate, return an explicit error result, or log the failure before falling back")
                .legitIf("returning `" + c.fallbackText()
                        + "` silently is the documented contract for this error — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}
