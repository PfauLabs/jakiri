package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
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
            var item = evaluateClass(program, rule, entry);
            if (item != null) {
                findings.add(item);
            }
        }
        return findings;
    }

    private static Finding.Item evaluateClass(Program program, Rules.Rule rule, Program.DeclEntry entry) {
        if (!program.isProductionDecl(entry)) {
            return null;
        }
        var d = entry.decl();
        if (d.kind() != DeclKind.CLASS || d.isAbstract()
                || !program.isLive(d.key()) || program.isExternalApi(entry)
                || !d.supertypes().isEmpty()
                || hasFrameworkClassAnnotation(d.annotations())) {
            return null;
        }

        var totalMethods = 0;
        var forwardersByField = new TreeMap<String, List<DeclFact>>();
        for (var mEntry : program.declsByOwner.getOrDefault(d.key(), List.of())) {
            var m = mEntry.decl();
            if (!isCountedInstanceMethod(m)) {
                continue;
            }
            totalMethods++;
            if (!m.isOverride() && m.body() != null && m.body().isPassThrough()
                    && m.body().passThroughReceiverFieldKey() != null) {
                forwardersByField
                        .computeIfAbsent(m.body().passThroughReceiverFieldKey(), k -> new ArrayList<>())
                        .add(m);
            }
        }
        if (totalMethods < MIN_METHODS || forwardersByField.isEmpty()) {
            return null;
        }

        String bestFieldKey = null;
        List<DeclFact> bestForwarders = List.of();
        for (var e : forwardersByField.entrySet()) {
            if (e.getValue().size() > bestForwarders.size()) {
                bestFieldKey = e.getKey();
                bestForwarders = e.getValue();
            }
        }
        var forwardCount = bestForwarders.size();
        if (forwardCount < MIN_METHODS || forwardCount * 10 < totalMethods * 7) {
            return null;
        }

        var fieldEntry = program.declsByKey.get(bestFieldKey);
        if (fieldEntry == null || fieldEntry.decl().fieldType() == null) {
            return null;
        }
        var targetTypeFq = fieldEntry.decl().fieldType().fqName();
        var rawFieldType = fieldEntry.decl().fieldType().rawText();
        // Wrapping an external library class is an intentional anti-corruption layer; generic specialization narrows the contract
        if (targetTypeFq == null || !program.declsByKey.containsKey(targetTypeFq)
                || (rawFieldType != null && rawFieldType.contains("<"))) {
            return null;
        }

        var targetSimple = Program.simpleName(targetTypeFq);
        return new Finding.Item(
                rule,
                d.key(),
                "`" + d.fqName() + "` is a pass-through layer over `" + targetSimple + "`",
                d.pos(),
                List.of(
                        forwardCount + " of its " + totalMethods
                                + " non-private instance methods only forward to field `"
                                + fieldEntry.decl().name() + "` (`" + targetTypeFq + "`) unchanged",
                        "forwards " + formatSampleForwarders(bestForwarders, targetSimple)
                ),
                "have callers use `" + targetSimple + "` directly and delete `" + d.name()
                        + "`, or add real behavior such as validation, caching, or error mapping",
                "`" + d.name() + "` is an intentional architectural boundary callers must go through — suppress with `"
                        + rule.suppression() + "`",
                null
        );
    }

    private static boolean isCountedInstanceMethod(DeclFact m) {
        return m.kind() == DeclKind.METHOD && !m.isStatic() && !m.isSynthetic() && !m.isGenerated()
                && m.visibility() != Visibility.PRIVATE
                && !OBJECT_METHODS.contains(m.name())
                && (m.body() == null || !m.body().isMainMethod());
    }

    private static String formatSampleForwarders(List<DeclFact> forwarders, String targetSimple) {
        var sample = new ArrayList<String>();
        for (var i = 0; i < Math.min(4, forwarders.size()); i++) {
            var fw = forwarders.get(i);
            var tgt = fw.body().passThroughTargetName() != null
                    ? fw.body().passThroughTargetName()
                    : targetSimple + "." + fw.name();
            sample.add("`" + fw.name() + "` -> `" + tgt + "`");
        }
        if (forwarders.size() > 4) {
            sample.add("and " + (forwarders.size() - 4) + " more");
        }
        return String.join(", ", sample);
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
