package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AccessorFact;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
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

    private record AccessorPlan(
            List<AccessorFact> getters,
            TreeSet<String> getterFields,
            int eligibleGetterFields,
            boolean allowClassLevelFluentGetter,
            List<AccessorFact> setters,
            TreeSet<String> setterFields,
            int eligibleSetterFields,
            boolean allowClassLevelFluentSetter
    ) {
        boolean isEmpty() {
            return getters.isEmpty() && setters.isEmpty();
        }
    }

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-accessor");
        var findings = new ArrayList<Finding.Item>();
        var builderClassKeys = collectBuilderClassKeys(program);

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            var d = entry.decl();
            if (cs.accessors().isEmpty()
                    || builderClassKeys.contains(d.key())
                    || BoilerplateRulesSupport.isHandledByHigherPriorityRule(program, entry, cs)) {
                return;
            }
            var plan = planAccessors(cs);
            if (plan.isEmpty()) return;

            var suggestions = new ArrayList<String>();
            if (!plan.getters().isEmpty()) {
                appendSuggestions(
                        "@Getter", plan.getters(), plan.getterFields().size(), plan.eligibleGetterFields(),
                        plan.allowClassLevelFluentGetter(), suggestions
                );
            }
            if (!plan.setters().isEmpty()) {
                appendSuggestions(
                        "@Setter", plan.setters(), plan.setterFields().size(), plan.eligibleSetterFields(),
                        plan.allowClassLevelFluentSetter(), suggestions
                );
            }

            var methodNames = new TreeSet<String>();
            for (var a : plan.getters()) methodNames.add(a.methodName() + "()");
            for (var a : plan.setters()) methodNames.add(a.methodName() + "()");
            var totalCount = plan.getters().size() + plan.setters().size();
            var pos = !plan.getters().isEmpty() ? plan.getters().get(0).pos() : plan.setters().get(0).pos();

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    totalCount + " hand-written trivial accessor(s) in `" + d.fqName()
                            + "` can use Lombok `@Getter`/`@Setter`",
                    pos,
                    List.of(
                            "trivial accessor method(s): " + String.join(", ", methodNames),
                            "Lombok is present on this unit's annotation processor path"
                    ),
                    "replace the hand-written accessor(s) with " + String.join(" and ", suggestions),
                    "explicit accessors are kept for Javadoc, debugging breakpoints, or non-standard visibility — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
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
        var classHasGetter = cs.hasAnyLombok(CLASS_GETTER_ANNOS);
        var classHasSetter = cs.hasAnyLombok(CLASS_SETTER_ANNOS);
        var classHasAccessors = cs.hasLombok("Accessors");

        var fieldsByName = new HashMap<String, FieldStructureFact>(cs.instanceFields().size() * 2);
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
            if (a.isGetter() && !a.style().isFluent()) {
                nonFluentGetterFields.add(a.fieldName());
            } else if (!a.isGetter() && !a.style().isFluent()) {
                nonFluentSetterFields.add(a.fieldName());
            }
        }
        var hasNonFluentSetter = !nonFluentSetterFields.isEmpty() || (classHasSetter && !classHasAccessors);
        var hasNonFluentGetter = !nonFluentGetterFields.isEmpty() || (classHasGetter && !classHasAccessors);

        var getters = new ArrayList<AccessorFact>();
        var setters = new ArrayList<AccessorFact>();
        var getterFields = new TreeSet<String>();
        var setterFields = new TreeSet<String>();

        for (var a : cs.accessors()) {
            if (!a.isEligibleForLombok()) continue;
            var f = fieldsByName.get(a.fieldName());
            if (f == null) continue;
            if (a.isGetter()) {
                if (!classHasGetter && !f.hasLombok("Getter")) {
                    var conflictsWithStandardSetter = a.style().isFluent()
                            && (nonFluentSetterFields.contains(a.fieldName())
                            || (!f.isFinal() && (classHasSetter || f.hasLombok("Setter"))
                                    && !classHasAccessors && !f.hasLombok("Accessors")));
                    if (!conflictsWithStandardSetter) {
                        getters.add(a);
                        getterFields.add(a.fieldName());
                    }
                }
            } else if (!classHasSetter && !f.hasLombok("Setter")) {
                var conflictsWithStandardGetter = a.style().isFluent()
                        && (nonFluentGetterFields.contains(a.fieldName())
                        || ((classHasGetter || f.hasLombok("Getter"))
                                && !classHasAccessors && !f.hasLombok("Accessors")));
                if (!conflictsWithStandardGetter) {
                    setters.add(a);
                    setterFields.add(a.fieldName());
                }
            }
        }
        return new AccessorPlan(
                getters, getterFields, eligibleGetterFields, !hasNonFluentSetter,
                setters, setterFields, eligibleSetterFields, !hasNonFluentGetter
        );
    }

    private static void appendSuggestions(
            String baseAnn,
            List<AccessorFact> group,
            int coveredFieldCount,
            int eligibleFieldCount,
            boolean allowClassLevelFluent,
            List<String> out
    ) {
        var byAnnotation = new TreeMap<String, TreeSet<String>>();
        for (var a : group) {
            var ann = baseAnn
                    + BoilerplateRulesSupport.accessLevelValueSuffix(a.visibility())
                    + a.style().lombokAccessorsModifier();
            byAnnotation.computeIfAbsent(ann, k -> new TreeSet<>()).add(a.fieldName());
        }
        var isFluentGroup = byAnnotation.size() == 1
                && byAnnotation.firstKey().contains("@Accessors(fluent = true)");
        if (byAnnotation.size() == 1 && coveredFieldCount >= eligibleFieldCount && eligibleFieldCount > 0
                && (!isFluentGroup || allowClassLevelFluent)) {
            out.add("class-level `" + byAnnotation.firstKey() + "`");
            return;
        }
        for (var e : byAnnotation.entrySet()) {
            out.add("field-level `" + e.getKey() + "` on " + formatNames(e.getValue()));
        }
    }

    private static String formatNames(TreeSet<String> names) {
        var parts = new ArrayList<String>(names.size());
        for (var n : names) parts.add("`" + n + "`");
        return String.join(", ", parts);
    }
}
