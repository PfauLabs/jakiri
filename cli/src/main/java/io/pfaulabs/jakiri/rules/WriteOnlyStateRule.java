package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.*;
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

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (isExemptField(program, entry, ownersWithNativeMethods)) {
                continue;
            }
            var summary = analyzeFieldWrites(d, program.refsByTarget.getOrDefault(d.key(), List.of()));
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
                    "read reflectively by a serializer, ORM, or debugger/JMX tool — suppress with `" + rule.suppression() + "`",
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

    private static boolean isExemptField(Program program, DeclEntry entry, Set<String> ownersWithNativeMethods) {
        var d = entry.decl();
        return d.kind() != DeclKind.FIELD
                || (d.ownerKey() != null && !program.isLive(d.ownerKey()))
                || program.isExternalApi(entry)
                || (d.name().equals("serialVersionUID") && d.isStatic() && d.isFinal())
                || (d.ownerFqName() != null && entry.unit().configClassFqNames().contains(d.ownerFqName()))
                || (entry.unit().hasReflectiveSerializer() && hasAnySerializationHint(program, d))
                || hasNonInertAnnotation(d)
                || (d.ownerKey() != null && ownersWithNativeMethods.contains(d.ownerKey()))
                || program.facts.externalRefs().bytecodeFields().contains(d.key());
    }

    private static WriteSummary analyzeFieldWrites(DeclFact d, List<RefFact> refs) {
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
        DeclEntry owner = program.declsByKey.get(field.ownerKey());
        if (owner == null) return false;
        for (String sup : owner.decl().supertypes()) {
            if (sup.equals("java.io.Serializable")) return true;
        }
        return !owner.decl().annotations().isEmpty();
    }

    private static boolean hasNonInertAnnotation(DeclFact d) {
        for (AnnotationFact a : d.annotations()) {
            String s = a.simpleName();
            if (!s.equals("Nullable") && !s.equals("NonNull") && !s.equals("NotNull")
                    && !s.equals("Deprecated") && !s.equals("SuppressWarnings")) {
                return true;
            }
        }
        return false;
    }
}
