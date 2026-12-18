package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports concrete, non-API, undecorated classes where at least 3 instance methods and at least 70%
 * of non-private instance methods only forward unchanged arguments to a single internal project field.
 */
@UtilityClass
public final class PassThroughLayerRule {
    private static final int MIN_METHODS = 3;

    private record DelegateSummary(int totalMethods, DeclFact field, String targetTypeFq, List<DeclFact> forwarders) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            if (!isCandidateClass(program, entry)) {
                continue;
            }
            var delegate = findDominantDelegate(program, entry);
            if (delegate != null) {
                findings.add(buildFinding(rule, entry.decl(), delegate));
            }
        }
        return findings;
    }

    private static boolean isCandidateClass(Program program, DeclEntry entry) {
        var d = entry.decl();
        return d.kind() == DeclKind.CLASS
                && !d.isAbstract()
                && program.isLive(d.key())
                && !program.isExternalApi(entry)
                && d.supertypes().isEmpty()
                && !program.hasFrameworkBindingAnnotation(d)
                && !program.hasMatchingAnnotation(d, program.models.roots().instantiatedAnnotations())
                && !program.hasMatchingAnnotation(d, program.models.reflection().proxyTypeAnnotations())
                && program.customAnnotations(d).isEmpty();
    }

    private static @Nullable DelegateSummary findDominantDelegate(Program program, DeclEntry entry) {
        var d = entry.decl();
        var totalMethods = 0;
        var forwardersByField = new TreeMap<String, List<DeclFact>>();
        for (var mEntry : program.declsByOwner.getOrDefault(d.key(), List.of())) {
            var m = mEntry.decl();
            if (!isCountedInstanceMethod(m)) {
                continue;
            }
            totalMethods++;
            if (!m.isOverride()
                    && m.body() != null
                    && m.body().isPassThrough()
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
        if (bestFieldKey == null || forwardCount < MIN_METHODS || forwardCount * 10 < totalMethods * 7) {
            return null;
        }

        var fieldEntry = program.declsByKey.get(bestFieldKey);
        if (fieldEntry == null || fieldEntry.decl().fieldType() == null) {
            return null;
        }
        var targetTypeFq = fieldEntry.decl().fieldType().fqName();
        var rawFieldType = fieldEntry.decl().fieldType().rawText();
        var targetTypeEntry = targetTypeFq != null ? program.declsByKey.get(targetTypeFq) : null;
        // Wrapping an external library class is an intentional anti-corruption layer; generic specialization narrows
        // the contract;
        // wrapping a narrower-visibility or cross-module type is an intentional facade
        if (targetTypeEntry == null
                || !targetTypeEntry.unit().projectPath().equals(entry.unit().projectPath())
                || program.hasNarrowerVisibility(targetTypeEntry.decl(), d.visibility())
                || (rawFieldType != null && rawFieldType.contains("<"))) {
            return null;
        }
        return new DelegateSummary(totalMethods, fieldEntry.decl(), targetTypeFq, bestForwarders);
    }

    private static Finding.Item buildFinding(Rules.Rule rule, DeclFact d, DelegateSummary delegate) {
        var targetSimple = Program.simpleName(delegate.targetTypeFq());
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message("`" + d.fqName() + "` is a pass-through layer over `" + targetSimple + "`")
                .pos(d.pos())
                .evidence(List.of(
                        delegate.forwarders().size() + " of its " + delegate.totalMethods()
                                + " non-private instance methods only forward to field `"
                                + delegate.field().name() + "` (`" + delegate.targetTypeFq() + "`) unchanged",
                        "forwards " + formatSampleForwarders(delegate.forwarders(), targetSimple)))
                .fix("have callers use `" + targetSimple + "` directly and delete `" + d.name()
                        + "`, or add real behavior such as validation, caching, or error mapping")
                .legitIf("`" + d.name()
                        + "` is an intentional architectural boundary callers must go through — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }

    private static boolean isCountedInstanceMethod(DeclFact m) {
        return m.kind() == DeclKind.METHOD
                && !m.isStatic()
                && !m.isSynthetic()
                && !m.isGenerated()
                && m.visibility() != Visibility.PRIVATE
                && !Program.isStandardObjectMethod(m)
                && (m.body() == null || !m.body().isMainMethod());
    }

    private static String formatSampleForwarders(List<DeclFact> forwarders, String targetSimple) {
        var sample = new ArrayList<String>();
        for (var i = 0; i < Math.min(4, forwarders.size()); i++) {
            var fw = forwarders.get(i);
            var body = fw.body();
            var tgt = body != null && body.passThroughTargetName() != null
                    ? body.passThroughTargetName()
                    : targetSimple + "." + fw.name();
            sample.add("`" + fw.name() + "` -> `" + tgt + "`");
        }
        if (forwarders.size() > 4) {
            sample.add("and " + (forwarders.size() - 4) + " more");
        }
        return String.join(", ", sample);
    }
}
