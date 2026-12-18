package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AccessorFact;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written trivial boilerplate getters and setters in Lombok-enabled modules
 * (grouped per class) that can be replaced with {@code @Getter}/{@code @Setter}.
 */
@UtilityClass
public final class LombokAccessorRule {
    private static final Set<String> CLASS_GETTER_ANNOS = Set.of("Getter", "Data", "Value");
    private static final Set<String> CLASS_SETTER_ANNOS = Set.of("Setter", "Data");

    private record AccessorGroup(
            String baseAnnotation,
            List<AccessorFact> accessors,
            int coveredFieldCount,
            int eligibleFieldCount,
            boolean allowClassLevelFluent) {
        boolean isEmpty() {
            return accessors.isEmpty();
        }
    }

    private record AccessorPlan(AccessorGroup getters, AccessorGroup setters) {
        boolean isEmpty() {
            return getters.isEmpty() && setters.isEmpty();
        }
    }

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var builderClassKeys = collectBuilderClassKeys(program);

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            var d = entry.decl();
            if (cs.accessors().isEmpty()
                    || builderClassKeys.contains(d.key())
                    || BoilerplateRulesSupport.tier(program, entry, cs) != BoilerplateTier.NONE) {
                return;
            }
            var plan = planAccessors(cs);
            if (plan.isEmpty()) return;

            var suggestions = new ArrayList<String>();
            if (!plan.getters().isEmpty()) {
                appendSuggestions(plan.getters(), suggestions);
            }
            if (!plan.setters().isEmpty()) {
                appendSuggestions(plan.setters(), suggestions);
            }

            var methodNames = new TreeSet<String>();
            for (var a : plan.getters().accessors()) methodNames.add(a.methodName() + "()");
            for (var a : plan.setters().accessors()) methodNames.add(a.methodName() + "()");
            var totalCount = plan.getters().accessors().size()
                    + plan.setters().accessors().size();
            var pos = !plan.getters().isEmpty()
                    ? plan.getters().accessors().getFirst().pos()
                    : plan.setters().accessors().getFirst().pos();

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message(totalCount + " hand-written trivial accessor(s) in `" + d.fqName()
                            + "` can use Lombok `@Getter`/`@Setter`")
                    .pos(pos)
                    .evidence(List.of(
                            "trivial accessor method(s): " + String.join(", ", methodNames),
                            "Lombok is present on this unit's annotation processor path"))
                    .fix("replace the hand-written accessor(s) with " + String.join(" and ", suggestions))
                    .legitIf(
                            "explicit accessors are kept for Javadoc, debugging breakpoints, or non-standard visibility — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        });
        return findings;
    }

    private static Set<String> collectBuilderClassKeys(Program program) {
        var keys = new HashSet<String>();
        for (var cs : program.classStructuresByKey.values()) {
            for (var bc : cs.builderCandidates()) {
                keys.add(bc.builderClassKey());
            }
        }
        return keys;
    }

    private static AccessorPlan planAccessors(ClassStructureFact cs) {
        var fieldsByName = HashMap.<String, FieldStructureFact>newHashMap(
                cs.instanceFields().size());
        var eligibleGetterFields = 0;
        var eligibleSetterFields = 0;
        for (var f : cs.instanceFields()) {
            fieldsByName.put(f.name(), f);
            if (!f.hasLombok("Getter")) eligibleGetterFields++;
            if (!f.isFinal() && !f.hasLombok("Setter")) eligibleSetterFields++;
        }

        // Lombok's @Accessors(fluent = true) applies to both @Getter and @Setter on the same target.
        // Avoid emitting fluent suggestions where the opposite accessor uses standard bean naming.
        var nonFluentGetterFields = new HashSet<String>();
        var nonFluentSetterFields = new HashSet<String>();
        for (var a : cs.accessors()) {
            if (!a.isEligibleForLombok() || !fieldsByName.containsKey(a.fieldName())) continue;
            if (!a.style().isFluent()) {
                (a.isGetter() ? nonFluentGetterFields : nonFluentSetterFields).add(a.fieldName());
            }
        }

        var getters = collectGroup(cs, fieldsByName, true, nonFluentSetterFields, eligibleGetterFields);
        var setters = collectGroup(cs, fieldsByName, false, nonFluentGetterFields, eligibleSetterFields);
        return new AccessorPlan(getters, setters);
    }

    private static AccessorGroup collectGroup(
            ClassStructureFact cs,
            Map<String, FieldStructureFact> fieldsByName,
            boolean getters,
            Set<String> nonFluentOppositeFields,
            int eligibleFieldCount) {
        var classHasAccessors = cs.hasLombok("Accessors");
        var classHasSelf = cs.hasAnyLombok(getters ? CLASS_GETTER_ANNOS : CLASS_SETTER_ANNOS);
        var classHasOpposite = cs.hasAnyLombok(getters ? CLASS_SETTER_ANNOS : CLASS_GETTER_ANNOS);
        var selfAnno = getters ? "Getter" : "Setter";
        var oppositeAnno = getters ? "Setter" : "Getter";
        var allowClassLevelFluent = nonFluentOppositeFields.isEmpty() && !(classHasOpposite && !classHasAccessors);

        var matched = new ArrayList<AccessorFact>();
        var coveredFields = new HashSet<String>();
        if (!classHasSelf) {
            for (var a : cs.accessors()) {
                if (a.isGetter() != getters || !a.isEligibleForLombok()) continue;
                var f = fieldsByName.get(a.fieldName());
                if (f == null || f.hasLombok(selfAnno)) continue;
                var oppositeAppliesToField = !getters || !f.isFinal();
                var conflictsWithStandardOpposite = a.style().isFluent()
                        && (nonFluentOppositeFields.contains(a.fieldName())
                                || (oppositeAppliesToField
                                        && (classHasOpposite || f.hasLombok(oppositeAnno))
                                        && !classHasAccessors
                                        && !f.hasLombok("Accessors")));
                if (!conflictsWithStandardOpposite) {
                    matched.add(a);
                    coveredFields.add(a.fieldName());
                }
            }
        }
        return new AccessorGroup(
                "@" + selfAnno, matched, coveredFields.size(), eligibleFieldCount, allowClassLevelFluent);
    }

    private static void appendSuggestions(AccessorGroup group, List<String> out) {
        var byAnnotation = new TreeMap<String, TreeSet<String>>();
        var allFluent = true;
        for (var a : group.accessors()) {
            if (!a.style().isFluent()) {
                allFluent = false;
            }
            var ann = group.baseAnnotation()
                    + BoilerplateRulesSupport.accessLevelValueSuffix(a.visibility())
                    + a.style().lombokAccessorsModifier();
            byAnnotation.computeIfAbsent(ann, k -> new TreeSet<>()).add(a.fieldName());
        }
        if (byAnnotation.size() == 1
                && group.coveredFieldCount() >= group.eligibleFieldCount()
                && group.eligibleFieldCount() > 0
                && (!allFluent || group.allowClassLevelFluent())) {
            out.add("class-level `" + byAnnotation.firstKey() + "`");
            return;
        }
        for (var e : byAnnotation.entrySet()) {
            out.add("field-level `" + e.getKey() + "` on " + formatNames(e.getValue()));
        }
    }

    private static String formatNames(Set<String> names) {
        var parts = new ArrayList<String>(names.size());
        for (var n : names) parts.add("`" + n + "`");
        return String.join(", ", parts);
    }
}
