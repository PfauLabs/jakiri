package io.pfaulabs.jakiri.rules.exceptions;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/// Reports catch blocks that throw a new exception without chaining the caught cause
/// (`throw new ServiceException(e.getMessage())`), or pointlessly re-wrap an already-unchecked
/// exception in `new RuntimeException(e)`.
@UtilityClass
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
            "java.lang.ClassNotFoundException");

    private record EligibleCatch(CatchFact catchFact, Pos throwPos) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var eligible = new ArrayList<EligibleCatch>();

        for (var u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (var c : u.catches()) {
                var throwPos = c.erasedThrowPos();
                if (throwPos == null || !program.isProductionFile(c.pos().file())) {
                    continue;
                }
                if (!c.reWrapsUnchecked() && !c.erasedUsesMessage() && !isBroadOrInfraCatch(c)) {
                    continue;
                }
                eligible.add(new EligibleCatch(c, throwPos));
            }
        }
        eligible.sort(Comparator.comparing(EligibleCatch::throwPos)
                .thenComparing(ec -> ec.catchFact().pos()));

        var findings = new ArrayList<Finding.Item>(eligible.size());
        var occurrences = new OccurrenceCounter();
        for (var ec : eligible) {
            var c = ec.catchFact();
            var throwPos = ec.throwPos();
            var owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();
            var caughtLabel = c.caughtLabel();

            if (c.reWrapsUnchecked()) {
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(occurrences.nextKey(owner + "#rewrap"))
                        .message("catch block needlessly wraps unchecked `" + caughtLabel + "` in `RuntimeException`")
                        .pos(throwPos)
                        .evidence(List.of(
                                "`" + caughtLabel + "` is already unchecked; wrapping it in `new RuntimeException("
                                        + c.varName() + ")` adds noise with no context"))
                        .fix("rethrow `" + c.varName() + "` directly or remove the redundant `try/catch`")
                        .legitIf("a boundary specifically requires a plain `RuntimeException` wrapper — suppress with `"
                                + rule.suppression() + "`")
                        .build());
            } else {
                var thrown = c.erasedThrownType() != null ? c.erasedThrownType() : "";
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(occurrences.nextKey(owner + "#erased:" + thrown))
                        .message("throwing `" + c.erasedThrownType() + "` without chaining caught `" + c.varName()
                                + "` erases the stack trace")
                        .pos(throwPos)
                        .evidence(List.of(
                                "caught `" + caughtLabel + " " + c.varName() + "` is not passed as the cause to `"
                                        + c.erasedThrownType() + "`",
                                "`" + c.erasedThrownType() + "` has a constructor accepting a `Throwable` cause"))
                        .fix("pass `" + c.varName() + "` as the cause argument when constructing `"
                                + c.erasedThrownType() + "`")
                        .legitIf(
                                "internal stack trace must deliberately be stripped at a security or API boundary — suppress with `"
                                        + rule.suppression() + "`")
                        .build());
            }
        }

        return findings;
    }

    private static boolean isBroadOrInfraCatch(CatchFact c) {
        if (c.isIgnoredVarName()) {
            return false;
        }
        return c.caughtTypes().stream()
                .anyMatch(t -> INFRA_OR_BROAD_EXCEPTIONS.contains(t) || t.endsWith("TimeoutException"));
    }
}
