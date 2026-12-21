package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.BodyFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports non-API, non-override methods that simply forward their arguments unchanged to another
 * method without adding validation, translation, logging, or framework behavior.
 */
@UtilityClass
public final class PassThroughRule {

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var instanceFieldCounts = new HashMap<String, Integer>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            var body = d.body();
            if (body == null || !isReportablePassThrough(program, entry, body, instanceFieldCounts)) {
                continue;
            }
            var targetLabel =
                    body.passThroughTargetName() != null ? body.passThroughTargetName() : body.passThroughTargetKey();
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("method `" + d.fqName() + "` only forwards its arguments unchanged to `" + targetLabel
                            + "`")
                    .pos(d.pos())
                    .evidence(List.of(
                            "body is a single call to `" + targetLabel
                                    + "` with identical parameter order and return type",
                            "adds no validation, translation, synchronization, or framework annotation"))
                    .fix("call `" + targetLabel + "` directly at call sites and delete `" + d.name() + "`")
                    .legitIf("this wrapper is an intentional facade or future extension point — suppress with `"
                            + rule.suppression() + "`")
                    .build());
        }
        return findings;
    }

    private static boolean isReportablePassThrough(
            Program program, DeclEntry entry, BodyFact body, Map<String, Integer> instanceFieldCounts) {
        var d = entry.decl();
        if (d.kind() != DeclKind.METHOD
                || !body.isPassThrough()
                || !program.isLive(d.key())
                || program.isExternalApi(entry)
                || program.hasFrameworkBindingAnnotation(d)
                || !program.overridesBySuperKey.getOrDefault(d.key(), Set.of()).isEmpty()) {
            return false;
        }
        var targetKey = body.passThroughTargetKey();
        var target = targetKey != null ? program.declsByKey.get(targetKey) : null;
        // Skip visibility-widening facades (including narrower enclosing target types), cross-package
        // protected bridges, and cross-module facades
        if (target != null
                && (program.hasNarrowerVisibility(target.decl(), d.visibility())
                        || (d.visibility() != Visibility.PRIVATE
                                && target.decl().visibility() == Visibility.PROTECTED
                                && !target.decl().packageName().equals(d.packageName()))
                        || !target.unit().projectPath().equals(entry.unit().projectPath()))) {
            return false;
        }
        // Skip domain-named wrappers around external/JDK operations and encapsulated field delegates
        if ((target == null && targetKey != null && isExternalEncapsulationWrapper(d, targetKey))
                || isEncapsulatedFieldDelegation(program, d, body, instanceFieldCounts)) {
            return false;
        }
        // Skip convenience adapters referenced via method reference
        return !program.hasMethodRef(d.key());
    }

    private static boolean isEncapsulatedFieldDelegation(
            Program program, DeclFact d, BodyFact body, Map<String, Integer> instanceFieldCounts) {
        var fieldKey = body.passThroughReceiverFieldKey();
        if (fieldKey == null || d.ownerKey() == null) return false;
        var fieldEntry = program.declsByKey.get(fieldKey);
        if (fieldEntry == null) return false;
        var fieldVis = fieldEntry.decl().visibility();
        if (fieldVis == Visibility.PUBLIC) return false;
        var owner = program.declsByKey.get(d.ownerKey());
        if (owner == null) return false;

        if (fieldVis == Visibility.PRIVATE) {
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
            return countInstanceFields(program, d.ownerKey(), instanceFieldCounts) > 1;
        }

        if (fieldVis == Visibility.PACKAGE) {
            var fieldPkg = fieldEntry.decl().packageName();
            for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                var caller = ref.fromDeclKey() != null ? program.declsByKey.get(ref.fromDeclKey()) : null;
                String callerPkg;
                if (caller != null) {
                    callerPkg = caller.decl().packageName();
                } else {
                    var fe = program.filesByPath.get(ref.pos().file());
                    callerPkg = fe != null ? fe.file().packageName() : null;
                }
                if (callerPkg != null && !callerPkg.equals(fieldPkg)) {
                    return true;
                }
            }
        }

        // For PACKAGE/PROTECTED fields on multi-field classes, exempt domain-named 0-arg accessors/actions.
        if (d.params().isEmpty() && countInstanceFields(program, d.ownerKey(), instanceFieldCounts) > 1) {
            var targetMethod = methodNameFromKey(body.passThroughTargetKey());
            return !targetMethod.isEmpty() && !d.name().equals(targetMethod);
        }
        return false;
    }

    private static int countInstanceFields(Program program, String ownerKey, Map<String, Integer> instanceFieldCounts) {
        return instanceFieldCounts.computeIfAbsent(ownerKey, key -> {
            var count = 0;
            for (var m : program.declsByOwner.getOrDefault(key, List.of())) {
                var md = m.decl();
                if (!md.isStatic() && !md.isSynthetic() && !md.isGenerated() && md.kind() == DeclKind.FIELD) {
                    count++;
                }
            }
            return count;
        });
    }

    private static boolean isExternalEncapsulationWrapper(DeclFact d, String targetKey) {
        if (targetKey.startsWith("sun.") || targetKey.startsWith("jdk.internal.") || targetKey.startsWith("com.sun.")) {
            return true;
        }
        var targetMethod = methodNameFromKey(targetKey);
        return !targetMethod.isEmpty() && !d.name().equals(targetMethod);
    }

    private static String methodNameFromKey(@Nullable String targetKey) {
        if (targetKey == null) {
            return "";
        }
        var hash = targetKey.indexOf('#');
        var paren = targetKey.indexOf('(', Math.max(0, hash));
        return (hash >= 0 && paren > hash) ? targetKey.substring(hash + 1, paren) : "";
    }
}
