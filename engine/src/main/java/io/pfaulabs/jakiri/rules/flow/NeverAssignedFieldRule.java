package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.WriteOnlyStateRule;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports fields that production code reads while nothing in the build assigns them anything but {@code null}: every
 * read sees the default value, and the code that depends on another one cannot run. The mirror image of
 * {@link WriteOnlyStateRule}.
 */
@UtilityClass
public final class NeverAssignedFieldRule {
    private static final int MAX_SHOWN = 4;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var materialized = MaterializedTypes.find(program);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            if (!isCandidate(program, entry, materialized)) {
                continue;
            }
            var d = entry.decl();
            var reads = new ArrayList<RefFact>();
            var nulls = new ArrayList<RefFact>();
            var assigned = false;
            for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                switch (ref.kind()) {
                    case READ -> {
                        if (program.isLiveProduction(ref) && !program.isGeneratedRef(ref)) {
                            reads.add(ref);
                        }
                    }
                    case WRITE_NULL -> nulls.add(ref);
                    default -> assigned = true;
                }
            }
            if (!assigned && !reads.isEmpty()) {
                findings.add(finding(rule, d, reads, nulls));
            }
        }
        return findings;
    }

    private static boolean isCandidate(Program program, DeclEntry entry, Set<String> materialized) {
        var d = entry.decl();
        var owner = d.ownerKey() == null ? null : program.declsByKey.get(d.ownerKey());
        return d.kind() == DeclKind.FIELD
                && owner != null
                && !d.isFinal()
                && !d.initialized()
                && !d.isSynthetic()
                && d.annotations().stream().noneMatch(a -> isMeaningful(a.fqName()))
                && program.isLive(owner.decl().key())
                && !program.isExternalApi(entry)
                && !program.isExternalApi(owner) // a subclass or a framework outside the build may fill it
                && !program.rootKeys.contains(d.key())
                && !materialized.contains(owner.decl().key())
                && !program.hasNativeMethod(owner.decl().key())
                && !program.facts.externalRefs().bytecodeFields().contains(d.key())
                && !program.facts.externalRefs().resourceFqNames().contains(d.ownerFqName())
                && !program.facts.externalRefs().stringLiteralFqNames().contains(d.ownerFqName())
                && (d.isStatic() || isBuiltByProject(program, owner.decl()));
    }

    /** Injection, configuration and mapping annotations fill a field; nullness and suppression ones do not. */
    private static boolean isMeaningful(String annotation) {
        var name = Program.simpleName(annotation);
        return !name.endsWith("Nullable")
                && !name.equals("SuppressWarnings")
                && !name.equals("Deprecated")
                && !name.equals("GuardedBy")
                && !name.equals("Getter");
    }

    private static boolean isBuiltByProject(Program program, DeclFact owner) {
        return owner.kind() == DeclKind.ENUM
                || !program.constructionsOf(owner.fqName()).isEmpty()
                || program.implementorsBySuperFq.containsKey(owner.fqName())
                || program.hasMatchingAnnotation(
                        owner, program.models.boilerplate().beanAnnotations());
    }

    private static Finding.Item finding(Rules.Rule rule, DeclFact d, List<RefFact> reads, List<RefFact> nulls) {
        var type = d.fieldType();
        String value;
        if (type == null || !type.isPrimitive()) {
            value = "null";
        } else {
            value = type.fqName().equals("boolean") ? "false" : "0";
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message("field `" + d.fqName() + "` is read but never assigned, so it is always `" + value + "`")
                .pos(d.pos())
                .evidence(List.of(
                        reads.size() + " production read(s): " + Locations.of(reads, MAX_SHOWN),
                        nulls.isEmpty()
                                ? "nothing in the build assigns it, tests included"
                                : "every assignment in the build sets it to `null`: " + Locations.of(nulls, MAX_SHOWN)))
                .fix("assign `" + d.name() + "` where its value was meant to come from, or remove it with the code that"
                        + " depends on it")
                .legitIf(
                        "something jakiri cannot see assigns it (reflection, a serializer, injection) — suppress with `"
                                + rule.suppression() + "`")
                .build();
    }
}
