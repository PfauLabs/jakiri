package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written nested {@code static} {@code *Builder} classes in Lombok-enabled modules
 * that can be replaced with {@code @Builder}.
 */
@UtilityClass
public final class LombokBuilderRule {
    private static final Set<String> BUILDER_ANNOS = Set.of("Builder", "SuperBuilder");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            if (cs.builderCandidates().isEmpty() || cs.hasAnyLombok(BUILDER_ANNOS)) return;
            var d = entry.decl();
            for (var bc : cs.builderCandidates()) {
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(bc.builderClassKey())
                        .message("hand-written builder `" + d.name() + "." + bc.builderSimpleName()
                                + "` can be replaced with Lombok `@Builder`")
                        .pos(bc.pos())
                        .evidence(List.of(
                                bc.matchingFieldCount() + " field(s) mirroring `" + d.name() + "`, "
                                        + bc.setterMethodCount() + " fluent mutator(s), and `build()`",
                                "Lombok is present on this unit's annotation processor path"))
                        .fix("annotate `" + d.name() + "` with `@Builder` and remove nested class `"
                                + bc.builderSimpleName() + "`")
                        .legitIf(
                                "the builder has custom validation, staged/typed builder steps, or non-standard API — suppress with `"
                                        + rule.suppression() + "`")
                        .build());
            }
        });
        return findings;
    }
}
