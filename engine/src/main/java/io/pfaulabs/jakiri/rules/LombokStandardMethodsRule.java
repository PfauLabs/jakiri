package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written boilerplate {@code equals}/{@code hashCode} and {@code toString} methods
 * in Lombok-enabled modules (grouped per class).
 */
@UtilityClass
public final class LombokStandardMethodsRule {
    private static final Set<String> EQ_HASH_ANNOS = Set.of("EqualsAndHashCode", "Data", "Value");
    private static final Set<String> TO_STRING_ANNOS = Set.of("ToString", "Data", "Value");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            var d = entry.decl();
            if (BoilerplateRulesSupport.isJpaEntity(program, d)
                    || BoilerplateRulesSupport.tier(program, entry, cs) != BoilerplateTier.NONE) {
                return;
            }
            var needEqHash =
                    cs.hasBoilerplateEquals() && cs.hasBoilerplateHashCode() && !cs.hasAnyLombok(EQ_HASH_ANNOS);
            var needToString = cs.hasBoilerplateToString() && !cs.hasAnyLombok(TO_STRING_ANNOS);
            if (!needEqHash && !needToString) return;

            var methods = new ArrayList<String>(2);
            var annotations = new ArrayList<String>(2);
            if (needEqHash) {
                methods.add("`equals`/`hashCode`");
                annotations.add(
                        cs.extendsObject()
                                ? "`@EqualsAndHashCode`"
                                : "`@EqualsAndHashCode(callSuper = true)` (or `false`)");
            }
            if (needToString) {
                methods.add("`toString`");
                annotations.add("`@ToString`");
            }

            var pos = needEqHash ? cs.equalsPos() : cs.toStringPos();
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("hand-written boilerplate " + String.join(" and ", methods) + " in `" + d.fqName()
                            + "` can use Lombok " + String.join(" and ", annotations))
                    .pos(pos != null ? pos : d.pos())
                    .evidence(List.of(
                            "standard field-by-field " + String.join(" and ", methods) + " implementation",
                            "Lombok is present on this unit's annotation processor path"))
                    .fix("annotate `" + d.name() + "` with " + String.join(" and ", annotations)
                            + " and delete the hand-written boilerplate method(s)")
                    .legitIf(
                            "exact `toString` format or custom equality semantics are depended on by callers or tests — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        });
        return findings;
    }
}
