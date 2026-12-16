package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import lombok.experimental.UtilityClass;

/**
 * Reports non-API, non-override methods that simply forward their arguments unchanged to another
 * method without adding validation, translation, logging, or framework behavior.
 */
@UtilityClass
public final class PassThroughRule {

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("pass-through");
        List<Finding.Item> findings = new ArrayList<>();
        Map<String, Integer> instanceFieldCounts = new HashMap<>();

        for (DeclEntry entry : program.prodDecls) {
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || !d.body().isPassThrough()) {
                continue;
            }
            if (!program.isLive(d.key())) {
                continue;
            }
            if (program.isExternalApi(entry)) {
                continue;
            }
            // Skip visibility-widening facades (e.g. public method exposing a private/package helper)
            String targetKey = d.body().passThroughTargetKey();
            DeclEntry target = targetKey != null ? program.declsByKey.get(targetKey) : null;
            if (target != null && Program.visibilityRank(target.decl().visibility()) < Program.visibilityRank(d.visibility())) {
                continue;
            }
            // Skip domain-named wrappers around external/JDK library operations (e.g. `isLive(k) -> set.contains(k)`
            // or `cacheUpperBounds(c, i) -> multimap.put(c, i)` encapsulating private internal state).
            if (target == null && targetKey != null && isExternalEncapsulationWrapper(d, targetKey)) {
                continue;
            }
            // Skip delegating to an encapsulated private field inside a multi-field, record, or contract class
            // (callers cannot bypass a private field; hollow single-field delegate classes are still flagged
            // by pass-through and pass-through-layer).
            if (isEncapsulatedPrivateFieldDelegation(program, d, instanceFieldCounts)) {
                continue;
            }
            // Skip if target is in a different module and this class serves as a module facade
            if (target != null && !target.unit().projectPath().equals(entry.unit().projectPath())) {
                continue;
            }
            // Skip if method is referenced as a method reference (convenience adapter)
            boolean usedAsMethodRef = false;
            for (RefFact r : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                if (r.kind() == RefKind.METHOD_REF) {
                    usedAsMethodRef = true;
                    break;
                }
            }
            if (usedAsMethodRef) {
                continue;
            }

            String targetLabel = d.body().passThroughTargetName() != null ? d.body().passThroughTargetName() : targetKey;
            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "method `" + d.fqName() + "` only forwards its arguments unchanged to `" + targetLabel + "`",
                    d.pos(),
                    List.of(
                            "body is a single call to `" + targetLabel + "` with identical parameter order and return type",
                            "adds no validation, translation, synchronization, or framework annotation"
                    ),
                    "call `" + targetLabel + "` directly at call sites and delete `" + d.name() + "`",
                    "this wrapper is an intentional facade or future extension point — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    private static boolean isEncapsulatedPrivateFieldDelegation(
            Program program,
            DeclFact d,
            Map<String, Integer> instanceFieldCounts
    ) {
        var fieldKey = d.body().passThroughReceiverFieldKey();
        if (fieldKey == null || d.ownerKey() == null) return false;
        var fieldEntry = program.declsByKey.get(fieldKey);
        if (fieldEntry == null || fieldEntry.decl().visibility() != Visibility.PRIVATE) return false;
        var owner = program.declsByKey.get(d.ownerKey());
        if (owner == null) return false;
        if (!owner.decl().supertypes().isEmpty() || owner.decl().kind() == DeclKind.RECORD) {
            return true;
        }
        int instanceFields = instanceFieldCounts.computeIfAbsent(d.ownerKey(), ownerKey -> {
            int count = 0;
            for (var m : program.declsByOwner.getOrDefault(ownerKey, List.of())) {
                var md = m.decl();
                if (!md.isStatic() && !md.isSynthetic() && !md.isGenerated() && md.kind() == DeclKind.FIELD) {
                    count++;
                }
            }
            return count;
        });
        return instanceFields > 1;
    }

    private static boolean isExternalEncapsulationWrapper(DeclFact d, String targetKey) {
        int hash = targetKey.indexOf('#');
        int paren = targetKey.indexOf('(', Math.max(0, hash));
        String targetMethod = (hash >= 0 && paren > hash) ? targetKey.substring(hash + 1, paren) : "";
        return !targetMethod.isEmpty() && !d.name().equals(targetMethod);
    }
}
