package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports record components and Lombok-backed fields that production code fills in and never reads: the value is
 * computed, passed along and lost. {@code unwired-code} keeps the components of a live record alive, and
 * {@code write-only-state} takes the generated getter of a Lombok class for a read.
 */
@UtilityClass
public final class UnreadPropertyRule {
    private static final int MAX_SHOWN = 3;
    private static final Set<String> GETTER_ANNOTATIONS = Set.of("Data", "Value", "Getter");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var usedAsWhole = MaterializedTypes.findUsedAsWhole(program);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            var owner = d.ownerKey() == null ? null : program.declsByKey.get(d.ownerKey());
            if (owner == null || usedAsWhole.contains(owner.decl().key()) || !isCandidate(program, entry, owner)) {
                continue;
            }
            var fills = fills(program, d, owner.decl());
            var reads = reads(program, d);
            if (!fills.isEmpty() && reads.stream().noneMatch(program::isLiveProduction)) {
                findings.add(finding(program, rule, d, owner.decl(), fills, reads));
            }
        }
        return findings;
    }

    private static boolean isCandidate(Program program, DeclEntry entry, DeclEntry owner) {
        var d = entry.decl();
        var isProperty = d.kind() == DeclKind.RECORD_COMPONENT
                || (d.kind() == DeclKind.FIELD && !d.isStatic() && hasGeneratedGetter(program, d, owner.decl()));
        return isProperty
                && !d.isOverride()
                && program.isProductionLive(owner.decl().key())
                && !program.isTestSupport(entry.unit())
                && !program.isExternalApi(owner)
                && !program.isExternalApi(entry)
                && !program.rootKeys.contains(d.key())
                && !program.rootKeys.contains(owner.decl().key())
                && !program.hasFrameworkBindingAnnotation(d)
                && program.customAnnotations(d).isEmpty()
                && !program.facts.externalRefs().bytecodeFields().contains(d.key())
                && !isAccessorUsedElsewhere(program, d);
    }

    private static boolean hasGeneratedGetter(Program program, DeclFact field, DeclFact owner) {
        var structure = program.classStructuresByKey.get(owner.key());
        if (structure == null) {
            return false;
        }
        for (var annotation : GETTER_ANNOTATIONS) {
            if (structure.hasLombok(annotation)) {
                return true;
            }
        }
        for (var f : structure.instanceFields()) {
            if (f.key().equals(field.key())) {
                return f.hasLombok("Getter");
            }
        }
        return false;
    }

    /** Compiled Kotlin or Groovy calls the accessor, or it implements a method of a project interface. */
    private static boolean isAccessorUsedElsewhere(Program program, DeclFact property) {
        for (var accessor : accessorKeys(property)) {
            if (program.facts.externalRefs().bytecodeMethods().contains(accessor)
                    || program.isInheritedOverride(accessor)) {
                return true;
            }
            var declared = program.declsByKey.get(accessor);
            if (declared != null
                    && (declared.decl().isOverride() || program.rootKeys.contains(accessor))
                    && !declared.decl().overriddenKeys().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> accessorKeys(DeclFact property) {
        var name = property.name();
        var capitalized = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        var prefix = property.ownerKey() + "#";
        var keys = new ArrayList<>(
                List.of(prefix + name + "()", prefix + "get" + capitalized + "()", prefix + "is" + capitalized + "()"));
        if (name.startsWith("is") && name.length() > 2) {
            keys.add(prefix + name + "()");
            keys.add(prefix + "get" + name.substring(2) + "()");
        }
        return keys;
    }

    private static List<RefFact> reads(Program program, DeclFact property) {
        var reads = new ArrayList<RefFact>();
        for (var ref : program.refsByTarget.getOrDefault(property.key(), List.of())) {
            if (ref.kind() == RefKind.READ && !program.isGeneratedRef(ref)) {
                reads.add(ref);
            }
        }
        for (var accessor : new TreeSet<>(accessorKeys(property))) {
            for (var ref : program.refsByTarget.getOrDefault(accessor, List.of())) {
                if (!program.isGeneratedRef(ref)) {
                    reads.add(ref);
                }
            }
        }
        return reads;
    }

    /** Where production code builds the owner or sets the field. */
    private static List<RefFact> fills(Program program, DeclFact property, DeclFact owner) {
        var fills = new ArrayList<RefFact>();
        for (var ref : program.refsByTarget.getOrDefault(property.key(), List.of())) {
            if ((ref.kind() == RefKind.WRITE || ref.kind() == RefKind.ALIAS_WRITE)
                    && !program.isGeneratedRef(ref)
                    && !isConstructorOf(program, owner, ref)
                    && program.isLiveProduction(ref)) {
                fills.add(ref);
            }
        }
        for (var ref : program.constructionsOf(owner.fqName())) {
            // The constructor call that `@Builder` generates says nothing until somebody asks for the builder.
            if (program.isLiveProduction(ref) && (!program.isGeneratedRef(ref) || isBuilderUsed(program, owner))) {
                fills.add(ref);
            }
        }
        return fills;
    }

    /** The assignment in a constructor runs only where somebody calls the constructor. */
    private static boolean isConstructorOf(Program program, DeclFact owner, RefFact ref) {
        var from = ref.fromDeclKey() == null ? null : program.declsByKey.get(ref.fromDeclKey());
        return from != null
                && from.decl().kind() == DeclKind.CONSTRUCTOR
                && owner.key().equals(from.decl().ownerKey());
    }

    private static boolean isBuilderUsed(Program program, DeclFact owner) {
        for (var factory : List.of("#builder()", "#toBuilder()")) {
            for (var ref : program.refsByTarget.getOrDefault(owner.key() + factory, List.of())) {
                if (!program.isGeneratedRef(ref) && program.isLiveProduction(ref)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Finding.Item finding(
            Program program,
            Rules.Rule rule,
            DeclFact property,
            DeclFact owner,
            List<RefFact> fills,
            List<RefFact> reads) {
        var name = owner.name() + "." + property.name();
        String readers;
        if (reads.isEmpty()) {
            readers = "nothing reads `" + name + "`, tests included";
        } else if (reads.stream()
                .noneMatch(r -> program.isProductionFile(r.pos().file()))) {
            readers = "only tests read `" + name + "`: " + Locations.of(reads, MAX_SHOWN);
        } else {
            readers = "only tests and dead code read `" + name + "`: " + Locations.of(reads, MAX_SHOWN);
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(property.key())
                .message("production code fills in `" + name + "` but never reads it")
                .pos(property.pos())
                .evidence(List.of(
                        "`" + owner.name() + "` is built or set at " + Locations.of(fills, MAX_SHOWN),
                        readers,
                        "production code does not print, serialize, compare or hash values of `" + owner.name() + "`"))
                .fix("read `" + property.name()
                        + "` where it was meant to matter, or remove it and the code that computes" + " it")
                .legitIf(
                        "something jakiri cannot see reads it (reflection, a template, another build) — suppress with `"
                                + rule.suppression() + "`")
                .build();
    }
}
