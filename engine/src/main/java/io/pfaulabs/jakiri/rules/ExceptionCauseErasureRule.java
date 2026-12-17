package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports catch blocks that throw a new exception without chaining the caught cause
 * ({@code throw new ServiceException(e.getMessage())}), or pointlessly re-wrap an already-unchecked
 * exception in {@code new RuntimeException(e)}.
 */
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
            "java.lang.ClassNotFoundException"
    );

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("exception-cause-erasure");
        var eligible = new ArrayList<CatchFact>();

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (var c : u.catches()) {
                if (c.erasedThrowPos() == null || !program.isProductionFile(c.pos().file())) {
                    continue;
                }
                if (!c.reWrapsUnchecked() && !c.erasedUsesMessage() && !isBroadOrInfraCatch(c)) {
                    continue;
                }
                eligible.add(c);
            }
        }
        eligible.sort(Comparator.comparing(CatchFact::erasedThrowPos).thenComparing(CatchFact::pos));

        var findings = new ArrayList<Finding.Item>(eligible.size());
        var occurrences = new HashMap<String, Integer>();
        for (var c : eligible) {
            var owner = c.fromDeclKey() != null ? c.fromDeclKey() : c.pos().file();
            var caughtLabel = c.caughtTypes().isEmpty() ? "Exception" : String.join(" | ", c.caughtTypes());

            if (c.reWrapsUnchecked()) {
                var baseKey = owner + "#rewrap";
                findings.add(new Finding.Item(
                        rule,
                        baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
                        "catch block needlessly wraps unchecked `" + caughtLabel + "` in `RuntimeException`",
                        c.erasedThrowPos(),
                        List.of("`" + caughtLabel + "` is already unchecked; wrapping it in `new RuntimeException(" + c.varName() + ")` adds noise with no context"),
                        "rethrow `" + c.varName() + "` directly or remove the redundant `try/catch`",
                        "a boundary specifically requires a plain `RuntimeException` wrapper — suppress with `" + rule.suppression() + "`",
                        null
                ));
            } else {
                var thrown = c.erasedThrownType() != null ? c.erasedThrownType() : "";
                var baseKey = owner + "#erased:" + thrown;
                findings.add(new Finding.Item(
                        rule,
                        baseKey + "#" + occurrences.merge(baseKey, 1, Integer::sum),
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
