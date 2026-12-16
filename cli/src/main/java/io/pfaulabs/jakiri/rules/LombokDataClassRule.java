package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.BoilerplateRulesSupport.DataClassKind;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports boilerplate immutable or mutable data-carrier classes in Lombok-enabled modules
 * (not eligible for {@code class-could-be-record}) that can be replaced with {@code @Value} or {@code @Data}.
 */
@UtilityClass
public final class LombokDataClassRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-data-class");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key()) || !entry.unit().hasLombok()) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null) continue;

            var kind = BoilerplateRulesSupport.classifyDataClass(program, entry, cs);
            if (kind == DataClassKind.NONE) continue;

            var ann = kind == DataClassKind.VALUE ? "@Value" : "@Data";
            var styleNote = BoilerplateRulesSupport.accessorStyleNote(cs.accessors());
            var superNote = cs.extendsObject() ? "" : " (and add `@EqualsAndHashCode(callSuper = true)` or `false` as appropriate)";
            var desc = kind == DataClassKind.VALUE
                    ? "immutable data-carrier class `" + d.fqName() + "` can use Lombok `@Value`"
                    : "mutable data-carrier class `" + d.fqName() + "` can use Lombok `@Data`";

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    desc,
                    d.pos(),
                    List.of(
                            cs.instanceFields().size() + " instance field(s) covered by "
                                    + cs.accessors().size() + " hand-written trivial accessor(s)",
                            "Lombok is present on this unit's annotation processor path"
                    ),
                    "annotate `" + d.name() + "` with `" + ann + "`" + styleNote + superNote
                            + " and remove the boilerplate accessors/constructors/Object methods",
                    "the class requires custom equality, lazy mutation, or JPA/ORM proxy semantics — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }
        return findings;
    }
}
