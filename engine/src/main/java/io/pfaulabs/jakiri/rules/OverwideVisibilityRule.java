package io.pfaulabs.jakiri.rules;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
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
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports {@code public} declarations in closed-world modules that are only referenced within their
 * own package (can be package-private) or only within their enclosing class (can be {@code private}).
 */
@UtilityClass
public final class OverwideVisibilityRule {
    /**
     * Annotations that never imply reflective/proxy/framework visibility requirements.
     * Unknown annotations are treated as non-inert by default; model-declared framework
     * annotations are checked separately before consulting this allowlist.
     */
    private static final FqMatcher INERT_ANNOTATIONS = FqMatcher.compile(Set.of(
            // JDK compiler & documentation annotations
            "java.lang.Deprecated",
            "java.lang.FunctionalInterface",
            "java.lang.Override",
            "java.lang.SafeVarargs",
            "java.lang.SuppressWarnings",
            // Nullability & static-analysis annotations
            "org.jetbrains.annotations.*",
            "org.jspecify.annotations.*",
            "org.checkerframework.*",
            "edu.umd.cs.findbugs.annotations.*",
            "org.springframework.lang.*",
            "org.eclipse.jdt.annotation.*",
            "javax.annotation.Nullable",
            "javax.annotation.Nonnull",
            "javax.annotation.CheckForNull",
            "javax.annotation.CheckReturnValue",
            "javax.annotation.ParametersAreNonnullByDefault",
            "javax.annotation.ParametersAreNullableByDefault",
            "javax.annotation.OverridingMethodsMustInvokeSuper",
            "javax.annotation.WillClose",
            "javax.annotation.WillNotClose",
            "javax.annotation.concurrent.*",
            "jakarta.annotation.Nullable",
            "jakarta.annotation.Nonnull",
            "jakarta.annotation.CheckForNull",
            "jakarta.annotation.ParametersAreNonnullByDefault",
            "jakarta.annotation.ParametersAreNullableByDefault",
            "androidx.annotation.NonNull",
            "androidx.annotation.Nullable",
            "androidx.annotation.CheckResult",
            "androidx.annotation.VisibleForTesting",
            "android.annotation.NonNull",
            "android.annotation.Nullable",
            "android.support.annotation.NonNull",
            "android.support.annotation.Nullable",
            "reactor.util.annotation.NonNull",
            "reactor.util.annotation.Nullable",
            "com.google.errorprone.annotations.*",
            "com.google.common.annotations.*",
            "io.swagger.*",
            // Lombok annotations (excluding lombok.extern.jackson.Jacksonized)
            "lombok.AllArgsConstructor",
            "lombok.Builder",
            "lombok.Builder.Default",
            "lombok.Builder.ObtainVia",
            "lombok.Cleanup",
            "lombok.Data",
            "lombok.EqualsAndHashCode",
            "lombok.EqualsAndHashCode.Exclude",
            "lombok.EqualsAndHashCode.Include",
            "lombok.Generated",
            "lombok.Getter",
            "lombok.NoArgsConstructor",
            "lombok.NonNull",
            "lombok.RequiredArgsConstructor",
            "lombok.Setter",
            "lombok.Singular",
            "lombok.SneakyThrows",
            "lombok.Synchronized",
            "lombok.ToString",
            "lombok.ToString.Exclude",
            "lombok.ToString.Include",
            "lombok.Value",
            "lombok.With",
            "lombok.experimental.*",
            "lombok.extern.apachecommons.*",
            "lombok.extern.flogger.*",
            "lombok.extern.java.*",
            "lombok.extern.jbosslog.*",
            "lombok.extern.log4j.*",
            "lombok.extern.slf4j.*"));

    private static final Set<String> REST_ENDPOINT_OWNER_ANNOTATIONS = Set.of(
            "org.springframework.web.bind.annotation.RestController",
            "org.springframework.web.bind.annotation.RestControllerAdvice",
            "org.springframework.web.bind.annotation.ResponseBody");

    private static final Set<String> ENDPOINT_HANDLER_ANNOTATIONS = Set.of(
            "org.springframework.web.bind.annotation.ResponseBody",
            "org.springframework.web.bind.annotation.RequestMapping",
            "org.springframework.web.bind.annotation.GetMapping",
            "org.springframework.web.bind.annotation.PostMapping",
            "org.springframework.web.bind.annotation.PutMapping",
            "org.springframework.web.bind.annotation.DeleteMapping",
            "org.springframework.web.bind.annotation.PatchMapping",
            "org.springframework.web.bind.annotation.ExceptionHandler",
            "org.springframework.web.service.annotation.HttpExchange",
            "org.springframework.web.service.annotation.GetExchange",
            "org.springframework.web.service.annotation.PostExchange",
            "org.springframework.web.service.annotation.PutExchange",
            "org.springframework.web.service.annotation.DeleteExchange",
            "org.springframework.web.service.annotation.PatchExchange",
            "org.springframework.graphql.data.method.annotation.QueryMapping",
            "org.springframework.graphql.data.method.annotation.MutationMapping",
            "org.springframework.graphql.data.method.annotation.SubscriptionMapping",
            "org.springframework.graphql.data.method.annotation.SchemaMapping",
            "org.springframework.graphql.data.method.annotation.BatchMapping",
            "org.springframework.ai.tool.annotation.Tool",
            "org.springframework.ai.mcp.annotation.McpTool",
            "org.springaicommunity.mcp.annotation.McpTool",
            "jakarta.ws.rs.GET",
            "jakarta.ws.rs.POST",
            "jakarta.ws.rs.PUT",
            "jakarta.ws.rs.DELETE",
            "jakarta.ws.rs.PATCH",
            "javax.ws.rs.GET",
            "javax.ws.rs.POST",
            "javax.ws.rs.PUT",
            "javax.ws.rs.DELETE",
            "javax.ws.rs.PATCH",
            "io.micronaut.http.annotation.Get",
            "io.micronaut.http.annotation.Post",
            "io.micronaut.http.annotation.Put",
            "io.micronaut.http.annotation.Delete",
            "io.micronaut.http.annotation.Patch");

    private record RefScope(Pos firstRef, int refCount, boolean allWithinTopLevel) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var serializedDtoTypes = collectSerializedDtoTypes(program);
        var boundFieldTypes = collectFrameworkBoundFieldTypes(program);
        var crossPackageTypes = new CrossPackageExposure(program, serializedDtoTypes).compute();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.visibility() != Visibility.PUBLIC
                    || !program.isLive(d.key())
                    || program.rootKeys.contains(d.key())
                    || isSkippedDeclaration(program, entry, d, serializedDtoTypes, boundFieldTypes)) {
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
                    ? program.topLevelOwner(d.ownerKey())
                    : null;
            var scope = inspectSamePackageRefs(program, d, isType, ownerTop);
            if (scope != null) {
                findings.add(buildFinding(
                        rule,
                        d,
                        scope.allWithinTopLevel() ? Visibility.PRIVATE : Visibility.PACKAGE,
                        scope.firstRef(),
                        scope.refCount()));
            }
        }
        return findings;
    }

    /**
     * Scans all external references to {@code d} (and its nested subtree if {@code isType}).
     * Returns {@code null} if there are zero external references or any cross-package reference.
     */
    private static @Nullable RefScope inspectSamePackageRefs(
            Program program, DeclFact d, boolean isType, @Nullable String ownerTop) {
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
                if (subtree != null
                        ? (from != null && subtree.contains(from))
                        : d.key().equals(from)) {
                    continue;
                }
                var fe = program.filesByPath.get(r.pos().file());
                var fromPkg = fe != null ? fe.file().packageName() : "";
                if (!declPkg.equals(fromPkg)) {
                    return null;
                }
                if (firstRef == null || r.pos().compareTo(firstRef) < 0) {
                    firstRef = r.pos();
                }
                refCount++;
                if (allWithinTopLevel
                        && ownerTop != null
                        && (from == null || !ownerTop.equals(program.topLevelOwner(from)))) {
                    allWithinTopLevel = false;
                }
            }
        }
        return firstRef == null ? null : new RefScope(firstRef, refCount, allWithinTopLevel);
    }

    private static Finding.Item buildFinding(
            Rules.Rule rule, DeclFact d, Visibility targetVis, Pos firstRef, int refCount) {
        var isPrivate = targetVis == Visibility.PRIVATE;
        var scopeLabel = isPrivate ? "its enclosing class" : "its own package `" + d.packageName() + "`";
        var targetDesc = isPrivate ? "`private`" : "package-private (remove `public`)";
        var msg = "`" + d.fqName() + "` is `public`, but only " + scopeLabel + " uses it";
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message(msg)
                .pos(d.pos())
                .evidence(List.of(
                        "not part of a published API or JPMS exported package",
                        "all " + refCount + " reference(s) stay inside " + scopeLabel + " (first at "
                                + firstRef.location() + ")"))
                .fix("narrow `" + d.name() + "` to " + targetDesc + ", and widen it again if another package needs it")
                .legitIf("external callers or reflection access `" + d.fqName() + "` across packages — suppress with `"
                        + rule.suppression() + "`")
                .autofix(new Finding.NarrowVisibility(d.declPos(), targetVis))
                .build();
    }

    private static boolean isSkippedDeclaration(
            Program program, DeclEntry entry, DeclFact d, Set<String> serializedDtoTypes, Set<String> boundFieldTypes) {
        if (d.kind() == DeclKind.RECORD_COMPONENT
                || d.kind() == DeclKind.ENUM_CONSTANT
                || d.kind() == DeclKind.ANNOTATION) {
            return true;
        }
        var isType = Program.isTypeDecl(d.kind());
        if (isType && program.configClassFqNames.contains(d.fqName())) {
            return true;
        }
        var ownerKey = d.ownerKey();
        var ownerEntry = ownerKey != null ? program.declsByKey.get(ownerKey) : null;
        var owner = ownerEntry != null ? ownerEntry.decl() : null;
        if (isStructurallyExposedMember(program, owner, d)) {
            return true;
        }
        if (d.kind() == DeclKind.METHOD && Program.isStandardObjectOrSerializationMethod(d)) {
            return true;
        }
        if (owner != null
                && isPublicBeanAccessor(d)
                && (serializedDtoTypes.contains(owner.fqName())
                        || program.configClassFqNames.contains(owner.fqName()))) {
            return true;
        }
        if (d.kind() == DeclKind.FIELD && program.hasReflectiveSerializer(entry.unit())) {
            return true;
        }
        if (isType && isReflectivelyInstantiatedClass(program, d, boundFieldTypes)) {
            return true;
        }
        return owner != null
                && d.kind() == DeclKind.CONSTRUCTOR
                && (owner.kind() == DeclKind.RECORD
                        || owner.kind() == DeclKind.ENUM
                        || program.hasReflectiveSerializer(entry.unit())
                        || program.configClassFqNames.contains(owner.fqName())
                        || hasNonInertAnnotation(program, owner)
                        || isReflectivelyInstantiatedClass(program, owner, boundFieldTypes));
    }

    private static boolean isStructurallyExposedMember(Program program, @Nullable DeclFact owner, DeclFact d) {
        return d.isOverride()
                || d.isNative()
                || (d.kind() == DeclKind.METHOD && d.isAbstract())
                || hasNonInertAnnotation(program, d)
                || (owner != null
                        && (owner.kind() == DeclKind.INTERFACE
                                || owner.kind() == DeclKind.ANNOTATION
                                || (d.kind() == DeclKind.METHOD && hasProxyTypeAnnotation(program, owner))));
    }

    private static boolean hasNonInertAnnotation(Program program, DeclFact d) {
        if (d.annotations().isEmpty()) {
            return false;
        }
        var roots = program.models.roots();
        var reflection = program.models.reflection();
        var annos = program.models.annotations();
        var config = program.models.config();
        if (program.hasMatchingAnnotation(d, roots.entryAnnotations())
                || program.hasMatchingAnnotation(d, roots.instantiatedAnnotations())
                || program.hasMatchingAnnotation(d, roots.bindingAnnotations())
                || program.hasMatchingAnnotation(d, reflection.proxyTypeAnnotations())
                || program.hasMatchingAnnotation(d, reflection.serializerTypeAnnotations())
                || program.hasMatchingAnnotation(d, annos.lifecycleAnnotations())
                || program.hasMatchingAnnotation(d, config.annotations())
                || program.hasMatchingAnnotation(d, config.fieldAnnotations())) {
            return true;
        }
        for (var a : d.annotations()) {
            var fq = a.fqName();
            if (fq.isEmpty() || !INERT_ANNOTATIONS.matches(fq)) {
                return true;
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

    private static boolean isReflectivelyInstantiatedClass(
            Program program, DeclFact typeDecl, Set<String> boundFieldTypes) {
        if ((typeDecl.kind() != DeclKind.CLASS && typeDecl.kind() != DeclKind.RECORD) || typeDecl.isAbstract()) {
            return false;
        }
        var frameworkSupers = program.models.reflection().instantiatedSupertypes();
        for (var sup : program.supertypeClosure(typeDecl.fqName())) {
            if (frameworkSupers.contains(sup)) {
                return true;
            }
        }
        return !program.isInstantiated(typeDecl.fqName())
                && (hasExternalClassLiteralRef(program, typeDecl) || boundFieldTypes.contains(typeDecl.fqName()));
    }

    private static Set<String> collectFrameworkBoundFieldTypes(Program program) {
        var types = new TreeSet<String>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            var fieldType = d.fieldType();
            if (d.kind() == DeclKind.FIELD
                    && fieldType != null
                    && !fieldType.fqName().isEmpty()
                    && program.isLive(d.key())
                    && program.hasFrameworkBindingAnnotation(d)) {
                types.add(TypeNames.stripArraySuffix(fieldType.fqName()));
            }
        }
        return types;
    }

    private static Set<String> collectSerializedDtoTypes(Program program) {
        var serialized = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        var payloadAnnos = program.models.reflection().payloadParamAnnotations();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (Program.isTypeDecl(d.kind())) {
                if (hasSerializerTypeAnnotation(program, d)) {
                    enqueueKnownType(program, d.fqName(), serialized, queue);
                }
                continue;
            }
            if (!program.hasReflectiveSerializer(entry.unit())) {
                continue;
            }
            var retType = d.returnType();
            if (retType != null && isEndpointHandler(program, d)) {
                collectKnownTypes(program, retType, serialized, queue);
            }
            if (!payloadAnnos.isEmpty()) {
                for (var param : d.params()) {
                    if (program.hasMatchingParamAnnotation(param, payloadAnnos)) {
                        collectKnownTypes(program, param.type(), serialized, queue);
                    }
                }
            }
        }
        while (!queue.isEmpty()) {
            var fq = queue.remove();
            var typeEntry = program.declsByKey.get(fq);
            if (typeEntry == null) {
                continue;
            }
            for (var sup : typeEntry.decl().supertypes()) {
                enqueueKnownType(program, TypeNames.stripArraySuffix(sup), serialized, queue);
            }
            for (var member : program.declsByOwner.getOrDefault(fq, List.of())) {
                var md = member.decl();
                var fieldType = md.fieldType();
                if ((md.kind() == DeclKind.FIELD || md.kind() == DeclKind.RECORD_COMPONENT)
                        && !md.isStatic()
                        && fieldType != null) {
                    collectKnownTypes(program, fieldType, serialized, queue);
                } else {
                    var getterRet = md.returnType();
                    if (getterRet != null && isPublicBeanGetter(md)) {
                        collectKnownTypes(program, getterRet, serialized, queue);
                    }
                }
            }
        }
        return serialized;
    }

    private static boolean hasSerializerTypeAnnotation(Program program, DeclFact typeDecl) {
        var serializerAnnos = program.models.reflection().serializerTypeAnnotations();
        if (serializerAnnos.isEmpty()) {
            return false;
        }
        if (program.hasMatchingAnnotation(typeDecl, serializerAnnos)) {
            return true;
        }
        for (var sup : program.supertypeClosure(typeDecl.fqName())) {
            if (!sup.equals(typeDecl.fqName())) {
                var supEntry = program.declsByKey.get(sup);
                if (supEntry != null && program.hasMatchingAnnotation(supEntry.decl(), serializerAnnos)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isEndpointHandler(Program program, DeclFact d) {
        if (d.kind() != DeclKind.METHOD || d.isStatic()) {
            return false;
        }
        if (program.hasMatchingAnnotation(d, ENDPOINT_HANDLER_ANNOTATIONS)) {
            return true;
        }
        var ownerKey = d.ownerKey();
        if (d.visibility() == Visibility.PUBLIC && ownerKey != null) {
            var ownerEntry = program.declsByKey.get(ownerKey);
            return ownerEntry != null
                    && program.hasMatchingAnnotation(ownerEntry.decl(), REST_ENDPOINT_OWNER_ANNOTATIONS);
        }
        return false;
    }

    private static void collectKnownTypes(
            Program program, TypeFact type, Set<String> serialized, ArrayDeque<String> queue) {
        TypeNames.collectTypeNames(type, fq -> enqueueKnownType(program, fq, serialized, queue));
    }

    private static void enqueueKnownType(Program program, String fq, Set<String> serialized, ArrayDeque<String> queue) {
        var entry = program.declsByKey.get(fq);
        if (entry != null && Program.isTypeDecl(entry.decl().kind()) && serialized.add(fq)) {
            queue.add(fq);
        }
    }

    private static boolean isPublicBeanAccessor(DeclFact d) {
        return isPublicBeanGetter(d) || isPublicBeanSetter(d);
    }

    private static boolean isPublicBeanGetter(DeclFact d) {
        return d.kind() == DeclKind.METHOD
                && d.visibility() == Visibility.PUBLIC
                && !d.isStatic()
                && d.params().isEmpty()
                && d.returnType() != null
                && !d.returnType().fqName().equals("void")
                && (hasBeanPrefix(d.name(), "get") || hasBeanPrefix(d.name(), "is"));
    }

    private static boolean isPublicBeanSetter(DeclFact d) {
        return d.kind() == DeclKind.METHOD
                && d.visibility() == Visibility.PUBLIC
                && !d.isStatic()
                && d.params().size() == 1
                && hasBeanPrefix(d.name(), "set");
    }

    private static boolean hasBeanPrefix(String name, String prefix) {
        return name.length() > prefix.length()
                && name.startsWith(prefix)
                && Character.isUpperCase(name.charAt(prefix.length()));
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

    /**
     * Collects type FQCNs referenced across packages (including via implicit record accessors /
     * enum methods via {@code targetOwnerFqName}) or exposed in the signature of any cross-package
     * declaration, propagated to a fixed point through exposed {@code public}/{@code protected}
     * members and record components.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class CrossPackageExposure {
        private final Program program;
        private final Set<String> serializedDtoTypes;
        private final Set<String> exposed = new LinkedHashSet<>();
        private final ArrayDeque<String> queue = new ArrayDeque<>();

        Set<String> compute() {
            seedDirectOwnerRefs();
            seedCrossPackageDecls();
            for (var fq : serializedDtoTypes) {
                markExposed(fq);
            }
            propagate();
            return exposed;
        }

        private void seedDirectOwnerRefs() {
            for (var u : program.facts.units()) {
                for (var ref : u.references()) {
                    var ownerFq = ref.targetOwnerFqName();
                    if (ownerFq.isEmpty() || exposed.contains(ownerFq)) continue;
                    var ownerEntry = program.declsByKey.get(ownerFq);
                    if (ownerEntry == null) continue;
                    var fe = program.filesByPath.get(ref.pos().file());
                    var fromPkg = fe != null ? fe.file().packageName() : "";
                    if (!ownerEntry.decl().packageName().equals(fromPkg)) {
                        markExposed(ownerFq);
                    }
                }
            }
        }

        private void seedCrossPackageDecls() {
            for (var entry : program.declsByKey.values()) {
                var d = entry.decl();
                var isType = Program.isTypeDecl(d.kind());
                var usedCrossPkg = program.isExternalApi(entry)
                        || (isType
                                && program.facts
                                        .externalRefs()
                                        .bytecodeCrossPackageTypes()
                                        .contains(d.fqName()))
                        || hasCrossPackageRef(
                                program, d.packageName(), program.refsByTarget.getOrDefault(d.key(), List.of()))
                        || (!isType
                                && hasCrossPackageDecl(
                                        program,
                                        d.packageName(),
                                        program.overridesBySuperKey.getOrDefault(d.key(), Set.of())))
                        || (isType
                                && hasCrossPackageDecl(
                                        program,
                                        d.packageName(),
                                        program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of())));
                if (!usedCrossPkg) continue;
                if (isType) {
                    markExposed(d.fqName());
                } else if (d.visibility() == Visibility.PUBLIC
                        || d.visibility() == Visibility.PROTECTED
                        || d.kind() == DeclKind.RECORD_COMPONENT) {
                    addSignatureTypes(d);
                }
            }
        }

        private void propagate() {
            while (!queue.isEmpty()) {
                var fq = queue.poll();
                var typeEntry = program.declsByKey.get(fq);
                if (typeEntry == null) continue;
                var typeDecl = typeEntry.decl();
                addSignatureTypes(typeDecl);
                if (typeDecl.ownerKey() != null) {
                    markExposed(typeDecl.ownerKey());
                }
                for (var member : program.declsByOwner.getOrDefault(fq, List.of())) {
                    var md = member.decl();
                    if (shouldPropagateMemberExposure(typeDecl, md)) {
                        addSignatureTypes(md);
                    }
                }
            }
        }

        private boolean shouldPropagateMemberExposure(DeclFact owner, DeclFact md) {
            if (Program.isTypeDecl(md.kind())) {
                return false;
            }
            if (md.kind() == DeclKind.RECORD_COMPONENT) {
                return true;
            }
            if (md.visibility() != Visibility.PUBLIC && md.visibility() != Visibility.PROTECTED) {
                return false;
            }
            return program.rootKeys.contains(md.key()) || isStructurallyExposedMember(program, owner, md);
        }

        private void addSignatureTypes(DeclFact d) {
            TypeNames.collectTypeNames(d.returnType(), this::markExposed);
            TypeNames.collectTypeNames(d.fieldType(), this::markExposed);
            for (var p : d.params()) {
                TypeNames.collectTypeNames(p.type(), this::markExposed);
            }
            for (var sup : d.supertypes()) {
                markExposed(TypeNames.stripArraySuffix(sup));
            }
        }

        private void markExposed(String fqName) {
            if (!fqName.isEmpty() && exposed.add(fqName)) {
                queue.add(fqName);
            }
        }
    }
}
