package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.TypeNames;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports fields (and internal collections/atomics) that are written to or mutated across the
 * build but never read anywhere.
 */
@UtilityClass
public final class WriteOnlyStateRule {
    private static final Set<String> FIELD_UNUSED_SUPPRESS_VALUES =
            Set.of("unused", "FieldCanBeLocal", "UnusedVariable", "UnusedDeclaration");

    private record WriteSummary(int writes, boolean allWritesPure, List<Pos> writeStmts) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var reflectivePayloadTypes = collectReflectivePayloadTypes(program);

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (isExemptField(program, entry, reflectivePayloadTypes)) {
                continue;
            }
            var summary = analyzeFieldWrites(program, d, program.refsByTarget.getOrDefault(d.key(), List.of()));
            if (summary == null) {
                continue;
            }
            Finding.Autofix autofix = (summary.allWritesPure() && d.visibility() == Visibility.PRIVATE)
                    ? new Finding.DeleteWriteOnly(d.key(), summary.writeStmts())
                    : null;
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("field `" + d.fqName() + "` is written " + summary.writes() + " time(s) but never read")
                    .pos(d.pos())
                    .evidence(List.of(
                            summary.writes() + " write/mutation site(s) and 0 reads across all modules and tests"))
                    .fix("delete field `" + d.name() + "` and its dead writes, or read the stored value where intended")
                    .legitIf(legitIf(program, d, rule))
                    .autofix(autofix)
                    .build());
        }
        return findings;
    }

    private static Set<String> collectReflectivePayloadTypes(Program program) {
        var payloadAnnos = program.models.reflection().payloadParamAnnotations();
        if (payloadAnnos.isEmpty()) {
            return Set.of();
        }
        var payloadTypes = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        for (var entry : program.declsByKey.values()) {
            for (var param : entry.decl().params()) {
                if (program.hasMatchingParamAnnotation(param, payloadAnnos)) {
                    TypeNames.collectTypeNames(param.type(), fq -> {
                        if (!fq.isEmpty() && payloadTypes.add(fq)) {
                            queue.add(fq);
                        }
                    });
                }
            }
        }
        // Propagate to supertypes (Feign/serializers encode superclass fields), subtypes, and nested field/record DTOs.
        while (!queue.isEmpty()) {
            var fq = queue.poll();
            for (var sup : program.supertypeClosure(fq)) {
                if (payloadTypes.add(sup)) {
                    queue.add(sup);
                }
            }
            for (var sub : program.implementorsBySuperFq.getOrDefault(fq, Set.of())) {
                if (payloadTypes.add(sub)) {
                    queue.add(sub);
                }
            }
            for (var member : program.declsByOwner.getOrDefault(fq, List.of())) {
                var md = member.decl();
                if ((md.kind() == DeclKind.FIELD || md.kind() == DeclKind.RECORD_COMPONENT)
                        && !md.isStatic()
                        && md.fieldType() != null) {
                    TypeNames.collectTypeNames(md.fieldType(), ft -> {
                        if ((program.declsByKey.containsKey(ft) || program.implementorsBySuperFq.containsKey(ft))
                                && payloadTypes.add(ft)) {
                            queue.add(ft);
                        }
                    });
                }
            }
        }
        return Set.copyOf(payloadTypes);
    }

    private static boolean isExemptField(Program program, DeclEntry entry, Set<String> reflectivePayloadTypes) {
        var d = entry.decl();
        return d.kind() != DeclKind.FIELD
                || (d.ownerKey() != null
                        && program.declsByKey.containsKey(d.ownerKey())
                        && !program.isLive(d.ownerKey()))
                || program.isExternalApi(entry)
                || d.isSerialVersionUid()
                || hasDirectUnusedSuppress(d)
                || isJfrEventField(program, d)
                || isSerializationProxyField(program, d)
                || (d.ownerFqName() != null && program.configClassFqNames.contains(d.ownerFqName()))
                || program.hasConfigFieldAnnotation(d)
                || (d.ownerFqName() != null && reflectivePayloadTypes.contains(d.ownerFqName()))
                || (program.hasReflectiveSerializer(entry.unit()) && hasAnySerializationHint(program, d))
                || program.hasFrameworkBindingAnnotation(d)
                || (d.ownerKey() != null && program.hasNativeMethod(d.ownerKey()))
                || isNativeImageReferencedField(program, d)
                || program.facts.externalRefs().bytecodeFields().contains(d.key());
    }

    private static boolean isNativeImageReferencedField(Program program, DeclFact field) {
        if (field.ownerFqName() == null) {
            return false;
        }
        var ext = program.facts.externalRefs();
        return ext.nativeImageAllFieldsTypes().contains(field.ownerFqName())
                || ext.nativeImageMembers()
                        .getOrDefault(field.ownerFqName(), Set.of())
                        .contains(field.name());
    }

    private static boolean isJfrEventField(Program program, DeclFact field) {
        return !field.isStatic()
                && field.ownerFqName() != null
                && program.supertypeClosure(field.ownerFqName()).contains("jdk.jfr.Event");
    }

    private static boolean hasDirectUnusedSuppress(DeclFact field) {
        for (var a : field.annotations()) {
            if (!a.fqName().equals("java.lang.SuppressWarnings")
                    && !a.simpleName().equals("SuppressWarnings")) {
                continue;
            }
            for (var val : a.stringArgs()) {
                if (FIELD_UNUSED_SUPPRESS_VALUES.contains(val)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSerializationProxyField(Program program, DeclFact field) {
        if (field.isStatic() || field.ownerKey() == null || field.ownerFqName() == null) {
            return false;
        }
        if (!program.supertypeClosure(field.ownerFqName()).contains("java.io.Serializable")) {
            return false;
        }
        if (isTransientField(program, field.ownerKey(), field.key())) {
            return false;
        }
        var hasReadResolve = false;
        for (var member : program.declsByOwner.getOrDefault(field.ownerKey(), List.of())) {
            var md = member.decl();
            if (md.kind() != DeclKind.METHOD || md.isStatic()) {
                continue;
            }
            if (md.name().equals("readResolve") && md.params().isEmpty()) {
                hasReadResolve = true;
            } else if (md.name().equals("writeObject")
                    && md.params().size() == 1
                    && md.params().getFirst().type().fqName().equals("java.io.ObjectOutputStream")) {
                return false;
            }
        }
        return hasReadResolve;
    }

    private static boolean isTransientField(Program program, String ownerKey, String fieldKey) {
        var cs = program.classStructuresByKey.get(ownerKey);
        if (cs == null) {
            return false;
        }
        for (var f : cs.instanceFields()) {
            if (f.key().equals(fieldKey)) {
                return f.isTransient();
            }
        }
        return false;
    }

    private static @Nullable WriteSummary analyzeFieldWrites(Program program, DeclFact d, List<RefFact> refs) {
        var writes = 0;
        var mutates = 0;
        var aliasWrites = 0;
        var allWritesPure = d.initializerPure();
        List<Pos> writeStmts = null;

        for (var r : refs) {
            var k = r.kind();
            if (k == RefKind.READ) {
                return null;
            }
            if (k == RefKind.WRITE
                    || k == RefKind.WRITE_NULL
                    || k == RefKind.ALIAS_WRITE
                    || k == RefKind.MUTATE_COLLECTION) {
                writes++;
                if (k == RefKind.MUTATE_COLLECTION) mutates++;
                if (k == RefKind.ALIAS_WRITE) aliasWrites++;
                var fromEntry = r.fromDeclKey() != null ? program.declsByKey.get(r.fromDeclKey()) : null;
                if (fromEntry != null && fromEntry.decl().isSynthetic()) {
                    // Processor-synthesized constructor/setter writes have no source statement to delete;
                    // deleting the field lets the annotation processor regenerate the member cleanly.
                    continue;
                }
                if (!r.writePure() || r.statementPos() == null) {
                    allWritesPure = false;
                } else {
                    if (writeStmts == null) {
                        writeStmts = new ArrayList<>();
                    }
                    writeStmts.add(r.statementPos());
                }
            }
        }
        // A mutable collection/object passed in from a caller (alias write) and mutated is observed by the caller.
        if (writes == 0 || (aliasWrites > 0 && mutates > 0)) {
            return null;
        }
        return new WriteSummary(writes, allWritesPure, writeStmts != null ? writeStmts : List.of());
    }

    private static boolean hasAnySerializationHint(Program program, DeclFact field) {
        if (field.ownerKey() == null) return false;
        var owner = program.declsByKey.get(field.ownerKey());
        if (owner == null) return false;
        var od = owner.decl();
        if (program.supertypeClosure(od.fqName()).contains("java.io.Serializable")) {
            return true;
        }
        return program.hasMatchingAnnotation(od, program.models.reflection().serializerTypeAnnotations())
                || program.hasMatchingAnnotation(
                        od, program.models.boilerplate().entityAnnotations())
                || program.hasMatchingAnnotation(od, program.models.roots().entryAnnotations());
    }

    private static String legitIf(Program program, DeclFact d, Rules.Rule rule) {
        var customAnnos = program.customAnnotations(d);
        if (!customAnnos.isEmpty()) {
            var quoted = String.join(
                    ", ", customAnnos.stream().map(a -> "\"" + a + "\"").toList());
            return "read reflectively via custom annotation (" + quoted + ") — add it to `[models.roots] "
                    + "binding_annotations` in `jakiri.toml`, or suppress with `" + rule.suppression() + "`";
        }
        return "read reflectively by a serializer, ORM, or debugger/JMX tool — suppress with `" + rule.suppression()
                + "`";
    }
}
