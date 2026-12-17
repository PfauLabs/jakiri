package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports fields (and internal collections/atomics) that are written to or mutated across the
 * build but never read anywhere.
 */
@UtilityClass
public final class WriteOnlyStateRule {
    private record WriteSummary(int writes, boolean allWritesPure, List<Pos> writeStmts) {}

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("write-only-state");
        var findings = new ArrayList<Finding.Item>();
        var ownersWithNativeMethods = collectNativeMethodOwners(program);
        var reflectivePayloadTypes = collectReflectivePayloadTypes(program);

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (isExemptField(program, entry, ownersWithNativeMethods, reflectivePayloadTypes)) {
                continue;
            }
            var summary = analyzeFieldWrites(program, d, program.refsByTarget.getOrDefault(d.key(), List.of()));
            if (summary == null) {
                continue;
            }
            Finding.Autofix autofix = (summary.allWritesPure() && d.visibility() == Visibility.PRIVATE)
                    ? new Finding.DeleteWriteOnly(d.key(), summary.writeStmts())
                    : null;
            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "field `" + d.fqName() + "` is written " + summary.writes() + " time(s) but never read",
                    d.pos(),
                    List.of(summary.writes() + " write/mutation site(s) and 0 reads across all modules and tests"),
                    "delete field `" + d.name() + "` and its dead writes, or read the stored value where intended",
                    legitIf(program, d, rule),
                    autofix
            ));
        }
        return findings;
    }

    private static Set<String> collectNativeMethodOwners(Program program) {
        var owners = new HashSet<String>();
        for (var u : program.facts.units()) {
            for (var d : u.declarations()) {
                if (d.isNative() && d.ownerKey() != null) {
                    owners.add(d.ownerKey());
                }
            }
        }
        return owners;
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
                if (param.type() != null && program.hasMatchingParamAnnotation(param, payloadAnnos)) {
                    OverwideVisibilityRule.collectTypeNames(param.type(), fq -> {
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
                        && !md.isStatic() && md.fieldType() != null) {
                    OverwideVisibilityRule.collectTypeNames(md.fieldType(), ft -> {
                        if ((program.declsByKey.containsKey(ft) || program.implementorsBySuperFq.containsKey(ft))
                                && payloadTypes.add(ft)) {
                            queue.add(ft);
                        }
                    });
                }
            }
        }
        return payloadTypes;
    }

    private static boolean isExemptField(
            Program program,
            DeclEntry entry,
            Set<String> ownersWithNativeMethods,
            Set<String> reflectivePayloadTypes
    ) {
        var d = entry.decl();
        return d.kind() != DeclKind.FIELD
                || (d.ownerKey() != null && !program.isLive(d.ownerKey()))
                || program.isExternalApi(entry)
                || (d.name().equals("serialVersionUID") && d.isStatic() && d.isFinal())
                || (d.ownerFqName() != null && program.configClassFqNames.contains(d.ownerFqName()))
                || program.hasConfigFieldAnnotation(d)
                || (d.ownerFqName() != null && reflectivePayloadTypes.contains(d.ownerFqName()))
                || (program.hasReflectiveSerializer(entry.unit()) && hasAnySerializationHint(program, d))
                || program.hasFrameworkBindingAnnotation(d)
                || (d.ownerKey() != null && ownersWithNativeMethods.contains(d.ownerKey()))
                || program.facts.externalRefs().bytecodeFields().contains(d.key());
    }

    private static WriteSummary analyzeFieldWrites(Program program, DeclFact d, List<RefFact> refs) {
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
            if (k == RefKind.WRITE || k == RefKind.ALIAS_WRITE || k == RefKind.MUTATE_COLLECTION) {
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
                || program.hasMatchingAnnotation(od, program.models.boilerplate().entityAnnotations())
                || program.hasMatchingAnnotation(od, program.models.roots().entryAnnotations());
    }

    private static String legitIf(Program program, DeclFact d, Rules.Rule rule) {
        var customAnnos = program.customAnnotations(d);
        if (!customAnnos.isEmpty()) {
            var quoted = String.join(", ", customAnnos.stream().map(a -> "\"" + a + "\"").toList());
            return "read reflectively via custom annotation (" + quoted + ") — add it to `[models.roots] "
                    + "binding_annotations` in `jakiri.toml`, or suppress with `" + rule.suppression() + "`";
        }
        return "read reflectively by a serializer, ORM, or debugger/JMX tool — suppress with `" + rule.suppression() + "`";
    }
}
