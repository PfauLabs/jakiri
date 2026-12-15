package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import io.github.onemorelint.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports non-API, non-override methods that simply forward their arguments unchanged to another
 * method without adding validation, translation, logging, or framework behavior.
 */
public final class PassThroughRule {
    private PassThroughRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("pass-through");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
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
            if (target != null && isNarrowerVisibility(target.decl().visibility(), d.visibility())) {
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
            if (isEncapsulatedPrivateFieldDelegation(program, d)) {
                continue;
            }
            // Skip if target is in a different module and this class serves as a module facade
            if (target != null && !target.unit().projectPath().equals(entry.unit().projectPath())) {
                continue;
            }
            // Skip if method is referenced as a method reference (convenience adapter)
            boolean usedAsMethodRef = program.refsByTarget.getOrDefault(d.key(), List.of()).stream()
                    .anyMatch(r -> r.ref().kind() == io.github.onemorelint.jakiri.semantic.Facts.RefKind.METHOD_REF);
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

    private static boolean isEncapsulatedPrivateFieldDelegation(Program program, DeclFact d) {
        var fieldKey = d.body().passThroughReceiverFieldKey();
        if (fieldKey == null || d.ownerKey() == null) return false;
        var fieldEntry = program.declsByKey.get(fieldKey);
        if (fieldEntry == null || fieldEntry.decl().visibility() != Visibility.PRIVATE) return false;
        var owner = program.declsByKey.get(d.ownerKey());
        if (owner == null) return false;
        if (!owner.decl().supertypes().isEmpty() || owner.decl().kind() == DeclKind.RECORD) {
            return true;
        }
        var instanceFields = 0;
        for (var m : program.declsByOwner.getOrDefault(d.ownerKey(), List.of())) {
            var md = m.decl();
            if (!md.isStatic() && !md.isSynthetic() && !md.isGenerated() && md.kind() == DeclKind.FIELD) {
                instanceFields++;
            }
        }
        return instanceFields > 1;
    }

    private static boolean isExternalEncapsulationWrapper(DeclFact d, String targetKey) {
        int hash = targetKey.indexOf('#');
        int paren = targetKey.indexOf('(', Math.max(0, hash));
        String targetMethod = (hash >= 0 && paren > hash) ? targetKey.substring(hash + 1, paren) : "";
        return !targetMethod.isEmpty() && !d.name().equals(targetMethod);
    }

    private static boolean isNarrowerVisibility(Visibility target, Visibility wrapper) {
        return rank(target) < rank(wrapper);
    }

    private static int rank(Visibility v) {
        return switch (v) {
            case PRIVATE -> 0;
            case PACKAGE -> 1;
            case PROTECTED -> 2;
            case PUBLIC -> 3;
        };
    }
}
