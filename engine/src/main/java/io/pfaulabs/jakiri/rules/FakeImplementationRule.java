package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports reachable production methods whose body is a placeholder stub
 * ({@code throw new UnsupportedOperationException("TODO...")}, empty TODO body, or stub return with TODO).
 */
@UtilityClass
public final class FakeImplementationRule {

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
