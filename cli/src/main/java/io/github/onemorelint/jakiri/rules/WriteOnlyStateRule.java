package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Program.RefEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports fields (and internal collections/atomics) that are written to or mutated across the
 * build but never read anywhere.
 */
public final class WriteOnlyStateRule {
    private WriteOnlyStateRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("write-only-state");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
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
            if (ownerHasNativeMethod(program, d.ownerKey())) {
                continue;
            }

            List<RefEntry> refs = program.refsByTarget.getOrDefault(d.key(), List.of());
            int writes = 0;
            int mutates = 0;
            int aliasWrites = 0;
            int reads = 0;
            boolean allWritesPure = d.initializerPure();
            List<Pos> writeStmts = new ArrayList<>();

            for (RefEntry re : refs) {
                RefKind k = re.ref().kind();
                if (k == RefKind.WRITE || k == RefKind.ALIAS_WRITE || k == RefKind.MUTATE_COLLECTION) {
                    writes++;
                    if (k == RefKind.MUTATE_COLLECTION) mutates++;
                    if (k == RefKind.ALIAS_WRITE) aliasWrites++;
                    if (!re.ref().writePure() || re.ref().statementPos() == null) {
                        allWritesPure = false;
                    } else {
                        writeStmts.add(re.ref().statementPos());
                    }
                } else if (k == RefKind.READ) {
                    reads++;
                }
            }

            if (writes == 0 || reads > 0) {
                continue;
            }
            // A mutable collection/object passed in from a caller (alias write) and mutated is observed by the caller.
            if (aliasWrites > 0 && mutates > 0) {
                continue;
            }

            Finding.Autofix autofix = (allWritesPure && d.visibility() == Visibility.PRIVATE)
                    ? new Finding.DeleteWriteOnly(d.key(), writeStmts)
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

    private static boolean ownerHasNativeMethod(Program program, String ownerKey) {
        if (ownerKey == null) return false;
        for (DeclEntry m : program.declsByOwner.getOrDefault(ownerKey, List.of())) {
            if (m.decl().isNative()) return true;
        }
        return false;
    }
}
