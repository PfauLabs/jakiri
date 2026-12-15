package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports reachable production methods whose body is a placeholder stub
 * ({@code throw new UnsupportedOperationException("TODO...")}, empty TODO body, or stub return with TODO).
 */
public final class FakeImplementationRule {
    private FakeImplementationRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("fake-implementation");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || !d.body().isFakeImpl()) {
                continue;
            }
            if (!program.isLive(d.key())) {
                continue;
            }

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "reachable production method `" + d.fqName() + "` has a placeholder implementation",
                    d.pos(),
                    List.of(d.body().fakeReason()),
                    "implement `" + d.name() + "` or remove it if the feature is not supported",
                    "intentionally unsupported operation on a read-only/immutable implementation — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }
}
