package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import lombok.experimental.UtilityClass;

/**
 * Reports {@code public} declarations in closed-world modules that are only referenced within their
 * own package (can be package-private) or only within their enclosing class (can be {@code private}).
 */
@UtilityClass
public final class OverwideVisibilityRule {
    private record RefScope(Pos firstRef, int refCount, boolean allWithinTopLevel) {}

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("overwide-visibility");
        var findings = new ArrayList<Finding.Item>();
        var crossPackageTypes = collectTypesExposedCrossPackage(program);
        var topLevelOwnerCache = new HashMap<String, String>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.visibility() != Visibility.PUBLIC
                    || !program.isLive(d.key())
                    || program.rootKeys.contains(d.key())
                    || isSkippedDeclaration(program, entry, d)) {
                continue;
            }
            var isType = Program.isTypeDecl(d.kind());
            if (isType && crossPackageTypes.contains(d.fqName())) {
                continue;
            }
            var crossPkgDerived = isType
                    ? program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of())
                    : program.overridesBySuperKey.getOrDefault(d.key(), Set.of());
            if (hasCrossPackageDecl(program, d.packageName(), crossPkgDerived)) {
                continue;
            }

            var ownerTop = (d.ownerKey() != null && (isType || crossPkgDerived.isEmpty()))
                    ? topLevelOwner(program, d.ownerKey(), topLevelOwnerCache)
                    : null;
            var scope = inspectSamePackageRefs(program, d, isType, ownerTop, topLevelOwnerCache);
            if (scope != null) {
                findings.add(buildFinding(
                        rule, d, scope.allWithinTopLevel() ? "private" : "", scope.firstRef(), scope.refCount()));
            }
        }
        return findings;
    }

    /**
     * Scans all external references to {@code d} (and its nested subtree if {@code isType}).
     * Returns {@code null} if there are zero external references or any cross-package reference.
     */
    private static RefScope inspectSamePackageRefs(
            Program program,
            DeclFact d,
            boolean isType,
            String ownerTop,
            Map<String, String> topLevelOwnerCache
    ) {
        Set<String> subtree = null;
        List<String> targetKeys;
        if (isType) {
            subtree = new HashSet<>();
            collectSubtreeKeys(program, d.key(), subtree);
            if (subtree.size() == 1) {
                targetKeys = List.of(d.key());
            } else {
                targetKeys = new ArrayList<>(subtree);
                Collections.sort(targetKeys);
            }
        } else {
            targetKeys = List.of(d.key());
        }

        Pos firstRef = null;
        var refCount = 0;
        var allWithinTopLevel = ownerTop != null;
        var declPkg = d.packageName();

        for (var k : targetKeys) {
            for (var r : program.refsByTarget.getOrDefault(k, List.of())) {
                var from = r.fromDeclKey();
                if (subtree != null ? (from != null && subtree.contains(from)) : d.key().equals(from)) {
                    continue;
                }
                var fe = program.filesByPath.get(r.pos().file());
                var fromPkg = fe != null ? fe.file().packageName() : "";
                if (!declPkg.equals(fromPkg)) {
                    return null;
                }
                if (firstRef == null) {
                    firstRef = r.pos();
                }
                refCount++;
                if (allWithinTopLevel
                        && (from == null || !ownerTop.equals(topLevelOwner(program, from, topLevelOwnerCache)))) {
                    allWithinTopLevel = false;
                }
            }
        }
        return refCount == 0 ? null : new RefScope(firstRef, refCount, allWithinTopLevel);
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
            if (Program.isStandardObjectOrSerializationMethod(d)) return true;
            if (!d.annotations().isEmpty()) return true;
        }
        if (d.kind() == DeclKind.FIELD && (program.hasReflectiveSerializer(entry.unit()) || !d.annotations().isEmpty())) {
            return true;
        }
        if (Program.isTypeDecl(d.kind())
                && (!d.annotations().isEmpty() || isReflectivelyInstantiatedClass(program, d))) {
            return true;
        }
        if (d.ownerKey() != null) {
            var owner = program.declsByKey.get(d.ownerKey());
            if (owner != null) {
                var ok = owner.decl().kind();
                if (ok == DeclKind.INTERFACE || ok == DeclKind.ANNOTATION) return true;
                if (d.kind() == DeclKind.METHOD && hasProxyTypeAnnotation(program, owner.decl())) {
                    return true;
                }
                if (d.kind() == DeclKind.CONSTRUCTOR && (ok == DeclKind.RECORD || ok == DeclKind.ENUM
                        || program.hasReflectiveSerializer(entry.unit())
                        || !owner.decl().annotations().isEmpty()
                        || isReflectivelyInstantiatedClass(program, owner.decl()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasProxyTypeAnnotation(Program program, DeclFact owner) {
        var proxyAnnos = program.models.reflection().proxyTypeAnnotations();
        if (proxyAnnos.isEmpty()) {
            return false;
        }
        if (program.hasMatchingAnnotation(owner, proxyAnnos)) {
            return true;
        }
        for (var sup : program.supertypeClosure(owner.fqName())) {
            if (!sup.equals(owner.fqName())) {
                var supEntry = program.declsByKey.get(sup);
                if (supEntry != null && program.hasMatchingAnnotation(supEntry.decl(), proxyAnnos)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isReflectivelyInstantiatedClass(Program program, DeclFact typeDecl) {
        if (typeDecl.kind() != DeclKind.CLASS || typeDecl.isAbstract()) {
            return false;
        }
        var frameworkSupers = program.models.reflection().instantiatedSupertypes();
        for (var sup : program.supertypeClosure(typeDecl.fqName())) {
            if (frameworkSupers.contains(sup)) {
                return true;
            }
        }
        return !program.instantiatedTypeFqNames.contains(typeDecl.fqName())
                && hasExternalClassLiteralRef(program, typeDecl);
    }

    private static boolean hasExternalClassLiteralRef(Program program, DeclFact typeDecl) {
        var key = typeDecl.key();
        var memberPrefix = key + "#";
        var nestedPrefix = key + ".";
        for (var r : program.refsByTarget.getOrDefault(key, List.of())) {
            if (r.kind() != RefKind.CLASS_LITERAL) {
                continue;
            }
            var from = r.fromDeclKey();
            if (from == null
                    || (!from.equals(key) && !from.startsWith(memberPrefix) && !from.startsWith(nestedPrefix))) {
                return true;
            }
        }
        return false;
    }

    private static void collectSubtreeKeys(Program program, String rootKey, Set<String> out) {
        if (!out.add(rootKey)) return;
        for (var child : program.declsByOwner.getOrDefault(rootKey, List.of())) {
            collectSubtreeKeys(program, child.decl().key(), out);
        }
    }

    private static boolean hasCrossPackageRef(Program program, String declPkg, List<RefFact> refs) {
        for (var r : refs) {
            var fe = program.filesByPath.get(r.pos().file());
            var fromPkg = fe != null ? fe.file().packageName() : "";
            if (!declPkg.equals(fromPkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCrossPackageDecl(Program program, String declPkg, Set<String> keys) {
        for (var key : keys) {
            var target = program.declsByKey.get(key);
            if (target != null && !declPkg.equals(target.decl().packageName())) {
                return true;
            }
        }
        return false;
    }

    private static String topLevelOwner(Program program, String declKey, Map<String, String> cache) {
        var cached = cache.get(declKey);
        if (cached != null) return cached;
        var cur = declKey;
        while (true) {
            var de = program.declsByKey.get(cur);
            if (de == null || de.decl().ownerKey() == null) {
                cache.put(declKey, cur);
                return cur;
            }
            var next = de.decl().ownerKey();
            var nextCached = cache.get(next);
            if (nextCached != null) {
                cache.put(declKey, nextCached);
                return nextCached;
            }
            cur = next;
        }
    }

    /**
     * Collects type FQCNs that are referenced across packages (including via implicit record
     * accessors / enum methods via {@code targetOwnerFqName}) or exposed in the signature (return
     * type, parameter type, field/record-component type, or supertype) of any cross-package
     * declaration, propagated to a fixed point.
     */
    private static Set<String> collectTypesExposedCrossPackage(Program program) {
        var exposed = new HashSet<String>();

        // 1. Direct cross-package references by targetOwnerFqName (covers implicit record accessors & inherited methods)
        for (var u : program.facts.units()) {
            for (var ref : u.references()) {
                var ownerFq = ref.targetOwnerFqName();
                if (ownerFq == null || ownerFq.isEmpty() || exposed.contains(ownerFq)) continue;
                var ownerEntry = program.declsByKey.get(ownerFq);
                if (ownerEntry == null) continue;
                var fe = program.filesByPath.get(ref.pos().file());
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
                    || (Program.isTypeDecl(d.kind()) && program.facts.externalRefs().bytecodeCrossPackageTypes().contains(d.fqName()))
                    || hasCrossPackageRef(program, d.packageName(), program.refsByTarget.getOrDefault(d.key(), List.of()));
            if (!usedCrossPkg) continue;
            if (Program.isTypeDecl(d.kind())) {
                exposed.add(d.fqName());
            }
            addSignatureTypes(d, exposed, null);
        }

        // 3. Fixed-point propagation: every exposed type exposes types named in its non-private members & record components
        var queue = new ArrayDeque<>(exposed);
        while (!queue.isEmpty()) {
            var fq = queue.poll();
            var typeEntry = program.declsByKey.get(fq);
            if (typeEntry == null) continue;
            addSignatureTypes(typeEntry.decl(), exposed, queue);
            for (var member : program.declsByOwner.getOrDefault(fq, List.of())) {
                var md = member.decl();
                if (md.visibility() == Visibility.PRIVATE && md.kind() != DeclKind.RECORD_COMPONENT) {
                    continue;
                }
                addSignatureTypes(md, exposed, queue);
            }
        }
        return exposed;
    }

    private static void addSignatureTypes(DeclFact d, Set<String> exposed, ArrayDeque<String> queue) {
        Consumer<String> sink = fq -> addExposed(fq, exposed, queue);
        collectTypeNames(d.returnType(), sink);
        collectTypeNames(d.fieldType(), sink);
        for (var p : d.params()) {
            collectTypeNames(p.type(), sink);
        }
        for (var sup : d.supertypes()) {
            addExposed(stripArraySuffix(sup), exposed, queue);
        }
    }

    private static void addExposed(String fqName, Set<String> exposed, ArrayDeque<String> queue) {
        if (fqName != null && !fqName.isEmpty() && exposed.add(fqName) && queue != null) {
            queue.add(fqName);
        }
    }

    static void collectTypeNames(TypeFact type, Consumer<String> out) {
        if (type == null) {
            return;
        }
        var base = stripArraySuffix(type.fqName());
        if (base != null && !base.isEmpty()) {
            out.accept(base);
        }
        var raw = type.rawText();
        if (raw == null || raw.isEmpty() || raw.equals(type.fqName())) {
            return;
        }
        extractReferencedTypeNames(raw, out);
    }

    static String stripArraySuffix(String fqName) {
        if (fqName == null) {
            return null;
        }
        var end = fqName.length();
        while (end >= 2 && fqName.charAt(end - 2) == '[' && fqName.charAt(end - 1) == ']') {
            end -= 2;
        }
        return end == fqName.length() ? fqName : fqName.substring(0, end);
    }

    private static void extractReferencedTypeNames(String raw, Consumer<String> out) {
        var len = raw.length();
        var i = 0;
        while (i < len) {
            var c = raw.charAt(i);
            if (c == '@') {
                i++;
                while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.')) {
                    i++;
                }
                if (i < len && raw.charAt(i) == '(') {
                    var depth = 1;
                    i++;
                    while (i < len && depth > 0) {
                        var ch = raw.charAt(i++);
                        if (ch == '"') {
                            while (i < len) {
                                var sc = raw.charAt(i++);
                                if (sc == '\\' && i < len) i++;
                                else if (sc == '"') break;
                            }
                        } else if (ch == '(') {
                            depth++;
                        } else if (ch == ')') {
                            depth--;
                        }
                    }
                }
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                var start = i;
                i++;
                while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.')) {
                    i++;
                }
                var token = raw.substring(start, i);
                if (!token.equals("extends") && !token.equals("super")) {
                    out.accept(token);
                }
            } else {
                i++;
            }
        }
    }
}
