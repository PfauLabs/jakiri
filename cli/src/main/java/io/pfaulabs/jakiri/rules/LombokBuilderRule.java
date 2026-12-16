package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written nested {@code static} {@code *Builder} classes in Lombok-enabled modules
 * that can be replaced with {@code @Builder}.
 */
@UtilityClass
public final class LombokBuilderRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-builder");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key()) || !entry.unit().hasLombok()) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null || cs.builderCandidates().isEmpty()) continue;

            if (cs.lombokAnnotations().contains("Builder") || cs.lombokAnnotations().contains("SuperBuilder")) {
                continue;
            }

            for (var bc : cs.builderCandidates()) {
                findings.add(new Finding.Item(
                        rule,
                        bc.builderClassKey(),
                        "hand-written builder `" + d.name() + "." + bc.builderSimpleName()
                                + "` can be replaced with Lombok `@Builder`",
                        bc.pos(),
                        List.of(
                                bc.matchingFieldCount() + " field(s) mirroring `" + d.name() + "`, "
                                        + bc.setterMethodCount() + " fluent mutator(s), and `build()`",
                                "Lombok is present on this unit's annotation processor path"
                        ),
                        "annotate `" + d.name() + "` with `@Builder` and remove nested class `" + bc.builderSimpleName() + "`",
                        "the builder has custom validation, staged/typed builder steps, or non-standard API — suppress with `"
                                + rule.suppression() + "`",
                        null
                ));
            }
        }
        return findings;
    }
}
