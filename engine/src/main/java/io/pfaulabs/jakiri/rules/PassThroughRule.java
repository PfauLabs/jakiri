package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports non-API, non-override methods that simply forward their arguments unchanged to another
 * method without adding validation, translation, logging, or framework behavior.
 */
@UtilityClass
public final class PassThroughRule {

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("pass-through");
        var findings = new ArrayList<Finding.Item>();
        var instanceFieldCounts = new HashMap<String, Integer>();

        for (var entry : program.prodDecls) {
            if (!isReportablePassThrough(program, entry, instanceFieldCounts)) {
                continue;
            }
            var d = entry.decl();
            var targetLabel = d.body().passThroughTargetName() != null
                    ? d.body().passThroughTargetName()
                    : d.body().passThroughTargetKey();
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

    private static boolean isReportablePassThrough(
            Program program,
            DeclEntry entry,
            Map<String, Integer> instanceFieldCounts
    ) {
        var d = entry.decl();
        if (d.kind() != DeclKind.METHOD || d.body() == null || !d.body().isPassThrough()
                || !program.isLive(d.key()) || program.isExternalApi(entry)
                || program.hasFrameworkBindingAnnotation(d)
                || !program.overridesBySuperKey.getOrDefault(d.key(), Set.of()).isEmpty()) {
            return false;
        }
        var targetKey = d.body().passThroughTargetKey();
        var target = targetKey != null ? program.declsByKey.get(targetKey) : null;
        // Skip visibility-widening facades (including narrower enclosing target types) and cross-module facades
        if (target != null && (hasNarrowerVisibility(program, target.decl(), d.visibility())
                || !target.unit().projectPath().equals(entry.unit().projectPath()))) {
            return false;
        }
        // Skip domain-named wrappers around external/JDK operations and encapsulated private field delegates
        if ((target == null && targetKey != null && isExternalEncapsulationWrapper(d, targetKey))
                || isEncapsulatedPrivateFieldDelegation(program, d, instanceFieldCounts)) {
            return false;
        }
        // Skip convenience adapters referenced via method reference
        for (var r : program.refsByTarget.getOrDefault(d.key(), List.of())) {
            if (r.kind() == RefKind.METHOD_REF) {
                return false;
            }
        }
        return true;
    }

    static boolean hasNarrowerVisibility(Program program, DeclFact target, Visibility wrapperVisibility) {
        var wrapperRank = Program.visibilityRank(wrapperVisibility);
        if (Program.visibilityRank(target.visibility()) < wrapperRank) {
            return true;
        }
        var ownerKey = target.ownerKey();
        while (ownerKey != null) {
            var owner = program.declsByKey.get(ownerKey);
            if (owner == null) {
                break;
            }
            if (Program.visibilityRank(owner.decl().visibility()) < wrapperRank) {
                return true;
            }
            ownerKey = owner.decl().ownerKey();
        }
        return false;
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
        // If any caller lives outside the enclosing class, it cannot reach the private field directly.
        for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
            if (ref.fromDeclKey() != null) {
                var caller = program.declsByKey.get(ref.fromDeclKey());
                var callerOwner = caller != null ? caller.decl().ownerKey() : null;
                if (callerOwner != null && !callerOwner.equals(d.ownerKey())) {
                    return true;
                }
            }
        }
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
