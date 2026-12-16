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
 * Reports hand-written boilerplate {@code equals}/{@code hashCode} and {@code toString} methods
 * in Lombok-enabled modules (grouped per class).
 */
@UtilityClass
public final class LombokStandardMethodsRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-standard-methods");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key()) || !entry.unit().hasLombok()) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null) continue;

            if (BoilerplateRulesSupport.isJpaEntity(cs)
                    || BoilerplateRulesSupport.isRecordCandidate(program, entry, cs)
                    || BoilerplateRulesSupport.isUtilityClassCandidate(program, entry, cs)
                    || BoilerplateRulesSupport.classifyDataClass(program, entry, cs) != DataClassKind.NONE) {
                continue;
            }

            var hasEqHashAnno = cs.lombokAnnotations().contains("EqualsAndHashCode")
                    || cs.lombokAnnotations().contains("Data")
                    || cs.lombokAnnotations().contains("Value");
            var hasToStringAnno = cs.lombokAnnotations().contains("ToString")
                    || cs.lombokAnnotations().contains("Data")
                    || cs.lombokAnnotations().contains("Value");

            var needEqHash = cs.hasBoilerplateEquals() && cs.hasBoilerplateHashCode() && !hasEqHashAnno;
            var needToString = cs.hasBoilerplateToString() && !hasToStringAnno;
            if (!needEqHash && !needToString) continue;

            var methods = new ArrayList<String>();
            var annotations = new ArrayList<String>();
            if (needEqHash) {
                methods.add("`equals`/`hashCode`");
                annotations.add(cs.extendsObject()
                        ? "`@EqualsAndHashCode`"
                        : "`@EqualsAndHashCode(callSuper = true)` (or `false`)");
            }
            if (needToString) {
                methods.add("`toString`");
                annotations.add("`@ToString`");
            }

            var pos = needEqHash ? cs.equalsPos() : cs.toStringPos();
            if (pos == null) pos = d.pos();

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "hand-written boilerplate " + String.join(" and ", methods) + " in `" + d.fqName()
                            + "` can use Lombok " + String.join(" and ", annotations),
                    pos,
                    List.of(
                            "standard field-by-field " + String.join(" and ", methods) + " implementation",
                            "Lombok is present on this unit's annotation processor path"
                    ),
                    "annotate `" + d.name() + "` with " + String.join(" and ", annotations)
                            + " and delete the hand-written boilerplate method(s)",
                    "exact `toString` format or custom equality semantics are depended on by callers or tests — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }
        return findings;
    }
}
