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

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("write-only-state");
        List<Finding.Item> findings = new ArrayList<>();

        Set<String> ownersWithNativeMethods = new HashSet<>();
        for (UnitFacts u : program.facts.units()) {
            for (DeclFact d : u.declarations()) {
                if (d.isNative() && d.ownerKey() != null) {
                    ownersWithNativeMethods.add(d.ownerKey());
                }
            }
        }

        for (DeclEntry entry : program.prodDecls) {
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.FIELD) {
                continue;
            }
            if (d.ownerKey() != null && !program.isLive(d.ownerKey())) {
                continue; // Whole owner class is dead
            }
            if (program.isExternalApi(entry)) {
                continue;
            }
            if (d.name().equals("serialVersionUID") && d.isStatic() && d.isFinal()) {
                continue;
            }
            // Skip fields on config classes (handled by inert-config-field) or reflective DTOs/entities
            if (d.ownerFqName() != null && entry.unit().configClassFqNames().contains(d.ownerFqName())) {
                continue;
            }
            if (entry.unit().hasReflectiveSerializer() && hasAnySerializationHint(program, d)) {
                continue;
            }
            // Skip annotated fields (DI @Inject/@Autowired/@Value/@Column/@JsonProperty etc.)
            if (hasNonInertAnnotation(d)) {
                continue;
            }
            // Skip fields on classes with JNI native methods
            if (d.ownerKey() != null && ownersWithNativeMethods.contains(d.ownerKey())) {
                continue;
            }
            if (program.facts.externalRefs().bytecodeFields().contains(d.key())) {
                continue;
            }

            List<RefFact> refs = program.refsByTarget.getOrDefault(d.key(), List.of());
            int writes = 0;
            int mutates = 0;
            int aliasWrites = 0;
            boolean hasRead = false;
            boolean allWritesPure = d.initializerPure();
            List<Pos> writeStmts = null;

            for (RefFact r : refs) {
                RefKind k = r.kind();
                if (k == RefKind.READ) {
                    hasRead = true;
                    break;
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

            if (writes == 0 || hasRead) {
                continue;
            }
            // A mutable collection/object passed in from a caller (alias write) and mutated is observed by the caller.
            if (aliasWrites > 0 && mutates > 0) {
                continue;
            }

            Finding.Autofix autofix = (allWritesPure && d.visibility() == Visibility.PRIVATE)
                    ? new Finding.DeleteWriteOnly(d.key(), writeStmts != null ? writeStmts : List.of())
                    : null;

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "field `" + d.fqName() + "` is written " + writes + " time(s) but never read",
                    d.pos(),
                    List.of(
                            writes + " write/mutation site(s) and 0 reads across all modules and tests"
                    ),
                    "delete field `" + d.name() + "` and its dead writes, or read the stored value where intended",
                    "read reflectively by a serializer, ORM, or debugger/JMX tool — suppress with `" + rule.suppression() + "`",
                    autofix
            ));
        }

        return findings;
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
