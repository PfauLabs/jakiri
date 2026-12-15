package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.AnnotationFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import io.github.onemorelint.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Reports concrete, non-API, undecorated classes where at least 3 instance methods and at least 70%
 * of non-private instance methods only forward unchanged arguments to a single internal project field.
 */
@UtilityClass
public final class PassThroughLayerRule {
    private static final int MIN_METHODS = 3;
    private static final Set<String> OBJECT_METHODS = Set.of(
            "equals", "hashCode", "toString", "compareTo", "clone", "close"
    );
    private static final Set<String> INERT_CLASS_ANNOTATIONS = Set.of(
            "java.lang.Deprecated",
            "java.lang.SuppressWarnings",
            "lombok.RequiredArgsConstructor",
            "lombok.AllArgsConstructor"
    );

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("pass-through-layer");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) continue;
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || d.isAbstract()) continue;
            if (!program.isLive(d.key()) || program.isExternalApi(entry)) continue;
            // Implementing an interface or extending a base class adapts a contract
            if (!d.supertypes().isEmpty()) continue;
            // Decorated classes (e.g. @Service, @Component, @Transactional) may exist for framework wiring
            if (hasFrameworkClassAnnotation(d.annotations())) continue;

            var members = program.declsByOwner.getOrDefault(d.key(), List.of());
            var totalMethods = 0;
            var forwardersByField = new TreeMap<String, List<DeclFact>>();

            for (var mEntry : members) {
                var m = mEntry.decl();
                if (m.kind() != DeclKind.METHOD || m.isStatic() || m.isSynthetic() || m.isGenerated()) continue;
                if (m.visibility() == Visibility.PRIVATE) continue;
                if (OBJECT_METHODS.contains(m.name())) continue;
                if (m.body() != null && m.body().isMainMethod()) continue;

                totalMethods++;
                if (!m.isOverride() && m.body() != null && m.body().isPassThrough()
                        && m.body().passThroughReceiverFieldKey() != null) {
                    forwardersByField
                            .computeIfAbsent(m.body().passThroughReceiverFieldKey(), k -> new ArrayList<>())
                            .add(m);
                }
            }

            if (totalMethods < MIN_METHODS || forwardersByField.isEmpty()) continue;

            String bestFieldKey = null;
            List<DeclFact> bestForwarders = List.of();
            for (var e : forwardersByField.entrySet()) {
                if (e.getValue().size() > bestForwarders.size()) {
                    bestFieldKey = e.getKey();
                    bestForwarders = e.getValue();
                }
            }

            var forwardCount = bestForwarders.size();
            if (forwardCount < MIN_METHODS || forwardCount * 10 < totalMethods * 7) continue;

            var fieldEntry = program.declsByKey.get(bestFieldKey);
            if (fieldEntry == null || fieldEntry.decl().fieldType() == null) continue;
            var targetTypeFq = fieldEntry.decl().fieldType().fqName();
            // Wrapping an external library class is an intentional anti-corruption layer
            if (targetTypeFq == null || !program.declsByKey.containsKey(targetTypeFq)) continue;
            // Fixing a generic type parameter narrows the dependency's contract
            var rawFieldType = fieldEntry.decl().fieldType().rawText();
            if (rawFieldType != null && rawFieldType.contains("<")) continue;

            var targetSimple = targetTypeFq.contains(".")
                    ? targetTypeFq.substring(targetTypeFq.lastIndexOf('.') + 1)
                    : targetTypeFq;
            var sample = new ArrayList<String>();
            for (var i = 0; i < Math.min(4, bestForwarders.size()); i++) {
                var fw = bestForwarders.get(i);
                var tgt = fw.body().passThroughTargetName() != null
                        ? fw.body().passThroughTargetName()
                        : targetSimple + "." + fw.name();
                sample.add("`" + fw.name() + "` -> `" + tgt + "`");
            }
            if (bestForwarders.size() > 4) {
                sample.add("and " + (bestForwarders.size() - 4) + " more");
            }

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "`" + d.fqName() + "` is a pass-through layer over `" + targetSimple + "`",
                    d.pos(),
                    List.of(
                            forwardCount + " of its " + totalMethods
                                    + " non-private instance methods only forward to field `"
                                    + fieldEntry.decl().name() + "` (`" + targetTypeFq + "`) unchanged",
                            "forwards " + String.join(", ", sample)
                    ),
                    "have callers use `" + targetSimple + "` directly and delete `" + d.name()
                            + "`, or add real behavior such as validation, caching, or error mapping",
                    "`" + d.name() + "` is an intentional architectural boundary callers must go through — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    private static boolean hasFrameworkClassAnnotation(List<AnnotationFact> annos) {
        for (var a : annos) {
            if (!INERT_CLASS_ANNOTATIONS.contains(a.fqName())) {
                return true;
            }
        }
        return false;
    }
}
