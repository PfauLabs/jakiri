package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Program.RefEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import io.github.onemorelint.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports {@code public} declarations in closed-world modules that are only referenced within their
 * own package (can be package-private) or only within their enclosing class (can be {@code private}).
 */
@UtilityClass
public final class OverwideVisibilityRule {
    private static final Set<String> OBJECT_AND_CONTRACT_METHODS = Set.of(
            "equals", "hashCode", "toString", "compareTo", "clone",
            "readResolve", "writeReplace", "readObject", "writeObject", "close"
    );

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("overwide-visibility");
        var findings = new ArrayList<Finding.Item>();
        var crossPackageTypes = collectTypesExposedCrossPackage(program);
        var ext = program.facts.externalRefs();

        for (var entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) continue;
            var d = entry.decl();
            if (d.visibility() != Visibility.PUBLIC) continue;
            if (!program.isLive(d.key()) || program.isExternalApi(entry)) continue;
            if (program.rootKeys.contains(d.key())) continue;
            if (isSkippedDeclaration(program, entry, d)) continue;
            if (ext.resourceFqNames().contains(d.fqName())
                    || ext.stringLiteralFqNames().contains(d.fqName())
                    || ext.serviceProviders().contains(d.fqName())
                    || ext.otherLangIdentifiers().contains(d.name())) {
                continue;
            }

            if (Program.isTypeDecl(d.kind())) {
                if (crossPackageTypes.contains(d.fqName())) continue;
                var refs = collectTypeExternalRefs(program, d.key());
                if (refs.isEmpty()) continue;
                var firstRef = refs.get(0).ref().pos();
                if (hasCrossPackageRef(program, d.packageName(), refs)
                        || hasCrossPackageSubtype(program, d.packageName(), d.fqName())) {
                    continue;
                }
                if (d.ownerKey() != null && allRefsWithinTopLevel(program, topLevelOwner(program, d.ownerKey()), refs)) {
                    findings.add(buildFinding(rule, d, "private", firstRef, refs.size()));
                } else {
                    findings.add(buildFinding(rule, d, "", firstRef, refs.size()));
                }
            } else {
                var refs = collectMemberExternalRefs(program, d.key());
                if (refs.isEmpty()) continue;
                var firstRef = refs.get(0).ref().pos();
                if (hasCrossPackageRef(program, d.packageName(), refs)
                        || hasCrossPackageOverride(program, d.packageName(), d.key())) {
                    continue;
                }
                var ownerTop = topLevelOwner(program, d.ownerKey());
                var hasOverrides = !program.overridesBySuperKey.getOrDefault(d.key(), Set.of()).isEmpty();
                if (!hasOverrides && ownerTop != null && allRefsWithinTopLevel(program, ownerTop, refs)) {
                    findings.add(buildFinding(rule, d, "private", firstRef, refs.size()));
                } else {
                    findings.add(buildFinding(rule, d, "", firstRef, refs.size()));
                }
            }
        }

        return findings;
    }

    private static Finding.Item buildFinding(Rules.Rule rule, DeclFact d, String targetVis, Pos firstRef, int refCount) {
        var scopeLabel = targetVis.isEmpty()
                ? "its own package `" + d.packageName() + "`"
                : "its enclosing class";
        var targetDesc = targetVis.isEmpty() ? "package-private (remove `public`)" : "`private`";
        var msg = "`" + d.fqName() + "` is `public`, but only " + scopeLabel + " uses it";
        return new Finding.Item(
                rule,
                d.key(),
                msg,
                d.pos(),
                List.of(
                        "not part of a published API or JPMS exported package",
                        "all " + refCount + " reference(s) stay inside " + scopeLabel
                                + " (first at " + firstRef.file() + ":" + firstRef.line() + ":" + firstRef.column() + ")"
                ),
                "narrow `" + d.name() + "` to " + targetDesc + ", and widen it again if another package needs it",
                "external callers or reflection access `" + d.fqName() + "` across packages — suppress with `"
                        + rule.suppression() + "`",
                new Finding.NarrowVisibility(d.declPos(), targetVis)
        );
    }

    private static boolean isSkippedDeclaration(Program program, DeclEntry entry, DeclFact d) {
        if (d.kind() == DeclKind.RECORD_COMPONENT
                || d.kind() == DeclKind.ENUM_CONSTANT
                || d.kind() == DeclKind.ANNOTATION) {
            return true;
        }
        if (d.isOverride() || d.isAbstract() || d.isNative()) return true;
        if (d.kind() == DeclKind.METHOD) {
            if (OBJECT_AND_CONTRACT_METHODS.contains(d.name())) return true;
            if (d.body() != null && d.body().isMainMethod()) return true;
            if (!d.annotations().isEmpty()) return true;
        }
        if (d.kind() == DeclKind.FIELD && (entry.unit().hasReflectiveSerializer() || !d.annotations().isEmpty())) {
            return true;
        }
        if (Program.isTypeDecl(d.kind()) && !d.annotations().isEmpty()) {
            return true;
        }
        if (d.ownerKey() != null) {
            var owner = program.declsByKey.get(d.ownerKey());
            if (owner != null) {
                var ok = owner.decl().kind();
                if (ok == DeclKind.INTERFACE || ok == DeclKind.ANNOTATION) return true;
                if (d.kind() == DeclKind.CONSTRUCTOR && (ok == DeclKind.RECORD || ok == DeclKind.ENUM
                        || entry.unit().hasReflectiveSerializer() || !owner.decl().annotations().isEmpty())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<RefEntry> collectTypeExternalRefs(Program program, String typeKey) {
        var subtree = new TreeSet<String>();
        collectSubtreeKeys(program, typeKey, subtree);
        var out = new ArrayList<RefEntry>();
        for (var k : subtree) {
            for (var re : program.refsByTarget.getOrDefault(k, List.of())) {
                var from = re.ref().fromDeclKey();
                if (from == null || !subtree.contains(from)) {
                    out.add(re);
                }
            }
        }
        return out;
    }

    private static List<RefEntry> collectMemberExternalRefs(Program program, String memberKey) {
        var out = new ArrayList<RefEntry>();
        for (var re : program.refsByTarget.getOrDefault(memberKey, List.of())) {
            if (!memberKey.equals(re.ref().fromDeclKey())) {
                out.add(re);
            }
        }
        return out;
    }

    private static void collectSubtreeKeys(Program program, String rootKey, Set<String> out) {
        if (!out.add(rootKey)) return;
        for (var child : program.declsByOwner.getOrDefault(rootKey, List.of())) {
            collectSubtreeKeys(program, child.decl().key(), out);
        }
    }

    private static boolean hasCrossPackageRef(Program program, String declPkg, List<RefEntry> refs) {
        for (var re : refs) {
            var fe = program.filesByPath.get(re.ref().fromFile());
            var fromPkg = fe != null ? fe.file().packageName() : "";
            if (!declPkg.equals(fromPkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCrossPackageSubtype(Program program, String declPkg, String fqName) {
        for (var subFq : program.implementorsBySuperFq.getOrDefault(fqName, Set.of())) {
            var sub = program.declsByKey.get(subFq);
            if (sub != null && !declPkg.equals(sub.decl().packageName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCrossPackageOverride(Program program, String declPkg, String memberKey) {
        for (var ovKey : program.overridesBySuperKey.getOrDefault(memberKey, Set.of())) {
            var ov = program.declsByKey.get(ovKey);
            if (ov != null && !declPkg.equals(ov.decl().packageName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean allRefsWithinTopLevel(Program program, String ownerTop, List<RefEntry> refs) {
        for (var re : refs) {
            var from = re.ref().fromDeclKey();
            if (from == null) return false;
            var callerTop = topLevelOwner(program, from);
            if (!ownerTop.equals(callerTop)) {
                return false;
            }
        }
        return true;
    }

    private static String topLevelOwner(Program program, String declKey) {
        var cur = declKey;
        while (cur != null) {
            var de = program.declsByKey.get(cur);
            if (de == null || de.decl().ownerKey() == null) {
                return cur;
            }
            cur = de.decl().ownerKey();
        }
        return null;
    }

    /**
     * Collects type FQCNs that are referenced across packages (including via implicit record
     * accessors / enum methods via {@code targetOwnerFqName}) or exposed in the signature (return
     * type, parameter type, field/record-component type, or supertype) of any cross-package
     * declaration, propagated to a fixed point.
     */
    private static Set<String> collectTypesExposedCrossPackage(Program program) {
        var exposed = new TreeSet<String>();

        // 1. Direct cross-package references by targetOwnerFqName (covers implicit record accessors & inherited methods)
        for (var u : program.facts.units()) {
            for (var ref : u.references()) {
                var ownerFq = ref.targetOwnerFqName();
                if (ownerFq == null || ownerFq.isEmpty()) continue;
                var ownerEntry = program.declsByKey.get(ownerFq);
                if (ownerEntry == null) continue;
                var fe = program.filesByPath.get(ref.fromFile());
                var fromPkg = fe != null ? fe.file().packageName() : "";
                if (!ownerEntry.decl().packageName().equals(fromPkg)) {
                    exposed.add(ownerFq);
                }
            }
        }

        // 2. Seed from every declaration that is published API or directly referenced across packages
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            var usedCrossPkg = program.isExternalApi(entry)
                    || hasCrossPackageRef(program, d.packageName(), program.refsByTarget.getOrDefault(d.key(), List.of()));
            if (!usedCrossPkg) continue;
            if (Program.isTypeDecl(d.kind())) {
                exposed.add(d.fqName());
            }
            addSignatureTypes(d, exposed);
        }

        // 3. Fixed-point propagation: every exposed type exposes types named in its non-private members & record components
        var changed = true;
        while (changed) {
            changed = false;
            for (var fq : List.copyOf(exposed)) {
                var typeEntry = program.declsByKey.get(fq);
                if (typeEntry == null) continue;
                for (var sup : typeEntry.decl().supertypes()) {
                    if (exposed.add(sup)) changed = true;
                }
                for (var member : program.declsByOwner.getOrDefault(fq, List.of())) {
                    var md = member.decl();
                    if (md.visibility() == Visibility.PRIVATE && md.kind() != DeclKind.RECORD_COMPONENT) {
                        continue;
                    }
                    var before = exposed.size();
                    addSignatureTypes(md, exposed);
                    if (exposed.size() != before) changed = true;
                }
            }
        }
        return exposed;
    }

    private static void addSignatureTypes(DeclFact d, Set<String> exposed) {
        if (d.returnType() != null && d.returnType().fqName() != null) {
            exposed.add(d.returnType().fqName());
        }
        if (d.fieldType() != null && d.fieldType().fqName() != null) {
            exposed.add(d.fieldType().fqName());
        }
        for (var p : d.params()) {
            if (p.type() != null && p.type().fqName() != null) {
                exposed.add(p.type().fqName());
            }
        }
        exposed.addAll(d.supertypes());
    }
}
