package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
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

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || !d.body().isFakeImpl()) {
                continue;
            }
            if (!program.isLive(d.key())) {
                continue;
            }
            var reason = d.body().fakeReason();
            if (reason == null) {
                continue;
            }

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("reachable production method `" + d.fqName() + "` has a placeholder implementation")
                    .pos(d.pos())
                    .evidence(List.of(reason))
                    .fix("implement `" + d.name() + "` or remove it if the feature is not supported")
                    .legitIf(
                            "intentionally unsupported operation on a read-only/immutable implementation — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        }

        return findings;
    }
}
