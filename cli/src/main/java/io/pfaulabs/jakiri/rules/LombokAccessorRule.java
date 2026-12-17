package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AccessorFact;
import io.pfaulabs.jakiri.semantic.Facts.AccessorStyle;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written trivial boilerplate getters and setters in Lombok-enabled modules
 * (grouped per class) that can be replaced with {@code @Getter}/{@code @Setter}.
 */
@UtilityClass
public final class LombokAccessorRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-accessor");
        var findings = new ArrayList<Finding.Item>();
        var builderClassKeys = new HashSet<String>();
        for (var cs : program.classStructuresByKey.values()) {
            for (var bc : cs.builderCandidates()) {
                builderClassKeys.add(bc.builderClassKey());
            }
        }

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key()) || !entry.unit().hasLombok()) continue;
            if (builderClassKeys.contains(d.key())) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null || cs.accessors().isEmpty()) continue;

            if (BoilerplateRulesSupport.isHandledByHigherPriorityRule(program, entry, cs)) {
                continue;
            }

            var classHasGetter = cs.lombokAnnotations().contains("Getter")
                    || cs.lombokAnnotations().contains("Data")
                    || cs.lombokAnnotations().contains("Value");
            var classHasSetter = cs.lombokAnnotations().contains("Setter")
                    || cs.lombokAnnotations().contains("Data");

            var fieldsByName = new HashMap<String, FieldStructureFact>();
            var eligibleGetterFields = 0;
            var eligibleSetterFields = 0;
            for (var f : cs.instanceFields()) {
                fieldsByName.put(f.name(), f);
                if (!f.lombokAnnotations().contains("Getter")) eligibleGetterFields++;
                if (!f.isFinal() && !f.lombokAnnotations().contains("Setter")) eligibleSetterFields++;
            }

            var getters = new ArrayList<AccessorFact>();
            var setters = new ArrayList<AccessorFact>();
            var getterFields = new TreeSet<String>();
            var setterFields = new TreeSet<String>();

            for (var a : cs.accessors()) {
                if (!BoilerplateRulesSupport.isEligibleAccessor(a)) continue;
                var f = fieldsByName.get(a.fieldName());
                if (f == null) continue;
                if (a.isGetter()) {
                    if (!classHasGetter && !f.lombokAnnotations().contains("Getter")) {
                        getters.add(a);
                        getterFields.add(a.fieldName());
                    }
                } else {
                    if (!classHasSetter && !f.lombokAnnotations().contains("Setter")) {
                        setters.add(a);
                        setterFields.add(a.fieldName());
                    }
                }
            }

            if (getters.isEmpty() && setters.isEmpty()) continue;

            var combined = new ArrayList<AccessorFact>(getters.size() + setters.size());
            combined.addAll(getters);
            combined.addAll(setters);

            var suggestions = new ArrayList<String>();
            if (!getters.isEmpty()) {
                appendAccessorSuggestions("@Getter", getters, getterFields.size(), eligibleGetterFields, suggestions);
            }
            if (!setters.isEmpty()) {
                appendAccessorSuggestions("@Setter", setters, setterFields.size(), eligibleSetterFields, suggestions);
            }

            var methodNames = new TreeSet<String>();
            for (var a : combined) methodNames.add(a.methodName() + "()");
            var pos = combined.get(0).pos();

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    combined.size() + " hand-written trivial accessor(s) in `" + d.fqName()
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
        }
        return findings;
    }

    private static void appendAccessorSuggestions(
            String baseAnn,
            List<AccessorFact> group,
            int coveredFieldCount,
            int eligibleFieldCount,
            List<String> out
    ) {
        var byAnnotation = new TreeMap<String, TreeSet<String>>();
        for (var a : group) {
            var ann = baseAnn + BoilerplateRulesSupport.accessLevelValueSuffix(a.visibility()) + styleSuffix(a.style());
            byAnnotation.computeIfAbsent(ann, k -> new TreeSet<>()).add(a.fieldName());
        }
        if (byAnnotation.size() == 1 && coveredFieldCount >= eligibleFieldCount && eligibleFieldCount > 0) {
            var ann = byAnnotation.firstKey();
            out.add("class-level `" + ann + "`");
            return;
        }
        for (var e : byAnnotation.entrySet()) {
            out.add("field-level `" + e.getKey() + "` on " + formatNames(e.getValue()));
        }
    }

    private static String styleSuffix(AccessorStyle style) {
        return switch (style) {
            case FLUENT_GET, FLUENT_SET -> " @Accessors(fluent = true)";
            case CHAINED_SET -> " @Accessors(chain = true)";
            case STANDARD_GET, STANDARD_IS, STANDARD_SET -> "";
        };
    }

    private static String formatNames(TreeSet<String> names) {
        var parts = new ArrayList<String>(names.size());
        for (var n : names) parts.add("`" + n + "`");
        return String.join(", ", parts);
    }
}
