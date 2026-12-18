package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports boilerplate immutable or mutable data-carrier classes in Lombok-enabled modules
 * (not eligible for {@code class-could-be-record}) that can be replaced with {@code @Value} or {@code @Data}.
 */
@UtilityClass
public final class LombokDataClassRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            var tier = BoilerplateRulesSupport.tier(program, entry, cs);
            if (tier != BoilerplateTier.VALUE && tier != BoilerplateTier.DATA) return;

            var d = entry.decl();
            var ann = tier == BoilerplateTier.VALUE ? "@Value" : "@Data";
            var styleNote = BoilerplateRulesSupport.accessorStyleNote(cs.accessors());
            var superNote = cs.extendsObject()
                    ? ""
                    : " (and add `@EqualsAndHashCode(callSuper = true)` or `false` as appropriate)";
            var desc = (tier == BoilerplateTier.VALUE ? "immutable" : "mutable") + " data-carrier class `" + d.fqName()
                    + "` can use Lombok `" + ann + "`";

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message(desc)
                    .pos(d.pos())
                    .evidence(List.of(
                            cs.instanceFields().size() + " instance field(s) covered by "
                                    + cs.accessors().size() + " hand-written trivial accessor(s)",
                            "Lombok is present on this unit's annotation processor path"))
                    .fix("annotate `" + d.name() + "` with `" + ann + "`" + styleNote + superNote
                            + " and remove the boilerplate accessors/constructors/Object methods")
                    .legitIf(
                            "the class requires custom equality, lazy mutation, or JPA/ORM proxy semantics — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        });
        return findings;
    }
}
