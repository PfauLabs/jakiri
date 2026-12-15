package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import io.github.onemorelint.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Reports production methods whose normalized, symbol-resolved AST bodies are identical to another
 * method once local variable and parameter names are alpha-renamed.
 */
@UtilityClass
public final class SemanticCloneRule {
    private static final int MIN_AST_NODES = 20;
    private static final int MIN_STATEMENTS = 3;
    private static final Set<String> BOILERPLATE_METHODS = Set.of(
            "equals", "hashCode", "toString", "compareTo"
    );

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("semantic-clone");
        var byHash = new TreeMap<String, List<DeclEntry>>();

        for (var entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) continue;
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || d.body().cloneFact() == null) continue;
            if (!program.isLive(d.key())) continue;
            if (BOILERPLATE_METHODS.contains(d.name())) continue;

            var cf = d.body().cloneFact();
            if (cf.nodeCount() < MIN_AST_NODES || cf.statementCount() < MIN_STATEMENTS) continue;
            byHash.computeIfAbsent(cf.hash(), k -> new ArrayList<>()).add(entry);
        }

        var findings = new ArrayList<Finding.Item>();
        for (var group : byHash.values()) {
            if (group.size() < 2) continue;
            group.sort(Comparator
                    .comparing((DeclEntry e) -> !program.isExternalApi(e))
                    .thenComparingInt(e -> -visibilityRank(e.decl().visibility()))
                    .thenComparing(e -> e.decl().pos()));

            var canonical = group.get(0).decl();
            for (var i = 1; i < group.size(); i++) {
                var dup = group.get(i).decl();
                var sameFile = canonical.pos().file().equals(dup.pos().file());
                var where = sameFile
                        ? "line " + canonical.pos().line()
                        : canonical.pos().file() + ":" + canonical.pos().line() + ":" + canonical.pos().column();
                findings.add(new Finding.Item(
                        rule,
                        dup.key(),
                        "`" + dup.fqName() + "` repeats the logic of `" + canonical.fqName() + "` in " + canonical.pos().file(),
                        dup.pos(),
                        List.of(
                                "with locals renamed, the parameters and body match `" + canonical.fqName()
                                        + "` at " + where + " (" + dup.body().cloneFact().statementCount() + " statements)",
                                "both resolve every non-local call, field, and type to the same declarations"
                        ),
                        "call `" + canonical.fqName() + "` instead and remove `" + dup.name() + "`",
                        "the two copies are meant to evolve independently — suppress with `" + rule.suppression() + "`",
                        null
                ));
            }
        }
        return findings;
    }

    private static int visibilityRank(Visibility v) {
        return switch (v) {
            case PUBLIC -> 3;
            case PROTECTED -> 2;
            case PACKAGE -> 1;
            case PRIVATE -> 0;
        };
    }
}
