package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/**
 * Closed-world root resolution for Java builds: published APIs (respecting JPMS {@code module-info.java}),
 * {@code main}, ServiceLoader SPI, Spring/Jakarta/Quarkus/Micronaut/JPA/Jackson/Android annotations,
 * Dagger/Guice awareness, reflection/resource references, and tests.
 */
@UtilityClass
final class UnwiredRoots {
    private static final Pattern PADDING_FIELD_NAME = Pattern.compile("(?:p|pad|padding|b|l)[0-9]+|pad|padding");

    private static final Set<String> INERT_ANNOTATION_EXACT = Set.of(
            "Override",
            "Deprecated",
            "SuppressWarnings",
            "FunctionalInterface",
            "SafeVarargs",
            "Nullable",
            "NonNull",
            "NotNull",
            "java.lang",
            "org.jspecify.annotations",
            "org.jetbrains.annotations",
            "edu.umd.cs.findbugs.annotations",
            "javax.annotation",
            "jakarta.annotation",
            "org.checkerframework",
            "com.google.errorprone.annotations",
            "lombok"
    );

    private static final String[] INERT_ANNOTATION_PREFIXES = {
            "java.lang.",
            "org.jspecify.annotations.",
            "org.jetbrains.annotations.",
            "edu.umd.cs.findbugs.annotations.",
            "javax.annotation.",
            "jakarta.annotation.",
            "org.checkerframework.",
            "com.google.errorprone.annotations.",
            "lombok."
    };

    private static final Set<String> KEEPING_INERT_ANNOTATIONS = Set.of(
            "jakarta.annotation.PostConstruct",
            "jakarta.annotation.PreDestroy",
            "jakarta.annotation.Resource",
            "javax.annotation.PostConstruct",
            "javax.annotation.PreDestroy",
            "javax.annotation.Resource"
    );

    private static final Set<String> DAGGER_GUICE_NON_ROOT_ANNOTATIONS = Set.of(
            "javax.inject.Inject",
            "jakarta.inject.Inject",
            "javax.inject.Singleton",
            "jakarta.inject.Singleton",
            "dagger.hilt.android.lifecycle.HiltViewModel",
            "dagger.hilt.android.AndroidEntryPoint"
    );

    private static final Set<String> CODEC_NON_ROOT_ANNOTATIONS = Set.of(
            "com.fasterxml.jackson.annotation.JsonIgnoreProperties",
            "com.fasterxml.jackson.annotation.JsonInclude",
            "com.fasterxml.jackson.databind.annotation.JsonSerialize",
            "com.fasterxml.jackson.databind.annotation.JsonDeserialize"
    );

    private static final Set<String> UNUSED_SUPPRESS_VALUES = Set.of(
            "unused",
            "all",
            "UnusedVariable",
            "UnusedMethod",
            "UnusedNestedClass",
            "UnusedDeclaration"
    );


    static Set<String> computeRoots(Program program) {
        Set<String> roots = new LinkedHashSet<>();
        ProgramFacts facts = program.facts;
        ExternalRefs ext = facts.externalRefs();

        Set<String> namedRootClasses = new HashSet<>();
        namedRootClasses.addAll(facts.mainClasses());
        namedRootClasses.addAll(facts.manifestClasses());
        namedRootClasses.addAll(ext.serviceProviders());
        namedRootClasses.addAll(ext.resourceFqNames());
        namedRootClasses.addAll(ext.stringLiteralFqNames());
        for (UnitFacts u : facts.units()) {
            namedRootClasses.addAll(u.jpmsServiceProviders());
        }

        // Single fused scan to collect:
        // 1) project-local inert annotations (not meta-annotated by any framework)
        // 2) classes containing a JVM cache-line padding block (>= 4 primitive pN/padN fields)
        // 3) methods/fields referenced by string in JUnit @MethodSource/@FieldSource/@EnabledIf/@DisabledIf
        Set<String> inertProjectAnnotations = new HashSet<>();
        Map<String, Integer> paddingCounts = new HashMap<>();
        Set<String> junitMethodRefs = new HashSet<>();
        for (DeclEntry entry : program.declsByKey.values()) {
            DeclFact d = entry.decl();
            if (d.kind() == DeclKind.ANNOTATION) {
                boolean activeAnnotation = false;
                for (AnnotationFact a : d.annotations()) {
                    if (a.fqName().equals("java.lang.annotation.Retention") || !isInertAnnotationFq(a.fqName())) {
                        activeAnnotation = true;
                        break;
                    }
                }
                if (!activeAnnotation) {
                    inertProjectAnnotations.add(d.fqName());
                }
            }
            if (d.ownerKey() != null && isPaddingFieldNameAndType(d)) {
                paddingCounts.merge(d.ownerKey(), 1, Integer::sum);
            }
            if (!d.annotations().isEmpty()) {
                collectJunitReflectiveMemberRefs(program, d, junitMethodRefs);
            }
        }

        Set<String> paddingOwnerKeys = new HashSet<>();
        for (var e : paddingCounts.entrySet()) {
            if (e.getValue() >= 4) {
                paddingOwnerKeys.add(e.getKey());
            }
        }

        // Precompute per-file @SuppressWarnings("unused") spans (empty for 99% of files)
        Map<String, List<Pos>> unusedSuppressSpans = buildUnusedSuppressSpans(program);

        for (DeclEntry entry : program.declsByKey.values()) {
            UnitFacts u = entry.unit();
            DeclFact d = entry.decl();

            // 1. Test units and test methods are roots (keeping directly tested production helpers live)
            if (u.isTest() || (d.body() != null && d.body().isTestMethod())) {
                roots.add(d.key());
                continue;
            }

            // 2. main() methods
            if (d.body() != null && d.body().isMainMethod()) {
                roots.add(d.key());
                continue;
            }

            // 3. Published library API or public API used by excluded modules
            if (program.isExternalApi(entry)) {
                roots.add(d.key());
                continue;
            }

            // 4. Classes named by mainClass, AndroidManifest, META-INF/services, resources, string literals, JPMS provides
            if (Program.isTypeDecl(d.kind()) && namedRootClasses.contains(d.fqName())) {
                rootTypeAndPublicMembers(program, d.key(), roots);
                continue;
            }

            // 5. Cross-language references (compiled Kotlin/Groovy/Scala bytecode and source identifiers)
            if ((Program.isTypeDecl(d.kind()) && ext.bytecodeTypes().contains(d.fqName()))
                    || ext.bytecodeMethods().contains(d.key())
                    || ext.bytecodeFields().contains(d.key())) {
                roots.add(d.key());
                continue;
            }
            if (!ext.otherLangIdentifiers().isEmpty() && ext.otherLangIdentifiers().contains(d.name())) {
                roots.add(d.key());
                continue;
            }

            // 6. Generated code roots outgoing refs (its own decls are never reported)
            if (d.isGenerated()) {
                roots.add(d.key());
                continue;
            }

            // 7. Framework annotations (Spring, Jakarta EE, Quarkus, Micronaut, JUnit extensions, JPA, JAX-RS, etc.)
            if (hasFrameworkRootAnnotation(u, d, inertProjectAnnotations)) {
                roots.add(d.key());
                if (Program.isTypeDecl(d.kind())) {
                    rootTypeAndPublicMembers(program, d.key(), roots);
                }
                continue;
            }

            // 8. Classes implementing ServiceLoader/Gradle Plugin/Servlet/Spring interfaces from external libs
            if (Program.isTypeDecl(d.kind()) && implementsFrameworkEntrySupertype(d)) {
                rootTypeAndPublicMembers(program, d.key(), roots);
                continue;
            }

            // 9. Standard @SuppressWarnings("unused"), JVM cache-line padding fields, and JUnit reflective refs
            if (hasSuppressUnused(unusedSuppressSpans, d)
                    || isCacheLinePaddingField(d, paddingOwnerKeys)
                    || isJunitReflectiveMember(d, junitMethodRefs)) {
                roots.add(d.key());
            }
        }

        return roots;
    }

    static boolean isPublishedApi(Program program, DeclEntry entry) {
        UnitFacts u = entry.unit();
        DeclFact d = entry.decl();
        boolean moduleExposed = u.isLibrary() || program.facts.usedByExcluded().contains(u.projectPath());
        if (!moduleExposed) {
            return false;
        }
        // Respect JPMS module-info.java exports: unexported public types are internal!
        if (u.hasModuleInfo() && !u.jpmsExportedPackages().contains(d.packageName())) {
            return false;
        }
        if (d.visibility() == Visibility.PUBLIC) {
            return isOwnerAccessible(program, d);
        }
        if (d.visibility() == Visibility.PROTECTED && d.ownerKey() != null) {
            DeclEntry owner = program.declsByKey.get(d.ownerKey());
            return owner != null && !owner.decl().isFinal() && program.isExternalApi(owner);
        }
        return false;
    }

    private static boolean isOwnerAccessible(Program program, DeclFact d) {
        String ownerKey = d.ownerKey();
        while (ownerKey != null) {
            DeclEntry owner = program.declsByKey.get(ownerKey);
            if (owner == null) {
                return true;
            }
            if (owner.decl().visibility() != Visibility.PUBLIC && owner.decl().visibility() != Visibility.PROTECTED) {
                return false;
            }
            ownerKey = owner.decl().ownerKey();
        }
        return true;
    }

    private static void rootTypeAndPublicMembers(Program program, String typeKey, Set<String> roots) {
        roots.add(typeKey);
        for (DeclEntry m : program.declsByOwner.getOrDefault(typeKey, List.of())) {
            if (m.decl().visibility() == Visibility.PUBLIC
                    || m.decl().visibility() == Visibility.PROTECTED
                    || m.decl().kind() == DeclKind.CONSTRUCTOR) {
                roots.add(m.decl().key());
            }
        }
    }

    private static boolean hasFrameworkRootAnnotation(UnitFacts u, DeclFact d, Set<String> inertProjectAnnotations) {
        for (AnnotationFact a : d.annotations()) {
            String fq = a.fqName();
            if (KEEPING_INERT_ANNOTATIONS.contains(fq)) {
                return true;
            }
            if (isInertAnnotationFq(fq) || inertProjectAnnotations.contains(fq)) {
                continue;
            }
            // Dagger/Guice @Inject on a class/constructor/field does not root an unreferenced class
            if (u.hasDaggerOrGuice() && DAGGER_GUICE_NON_ROOT_ANNOTATIONS.contains(fq)) {
                continue;
            }
            // Pure codec annotations on classes without supertypes don't root an unused DTO
            if (Program.isTypeDecl(d.kind()) && d.supertypes().isEmpty() && CODEC_NON_ROOT_ANNOTATIONS.contains(fq)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static boolean isInertAnnotationFq(String fq) {
        if (INERT_ANNOTATION_EXACT.contains(fq)) {
            return true;
        }
        for (String prefix : INERT_ANNOTATION_PREFIXES) {
            if (fq.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsFrameworkEntrySupertype(DeclFact d) {
        for (String sup : d.supertypes()) {
            if (sup.startsWith("org.gradle.api.Plugin")
                    || sup.startsWith("jakarta.servlet.")
                    || sup.startsWith("javax.servlet.")
                    || sup.startsWith("android.app.")
                    || sup.startsWith("androidx.")
                    || sup.startsWith("org.springframework.boot.CommandLineRunner")
                    || sup.startsWith("org.springframework.boot.ApplicationRunner")
                    || sup.startsWith("org.springframework.context.ApplicationListener")
                    || sup.startsWith("org.junit.jupiter.api.extension.")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCacheLinePaddingField(DeclFact d, Set<String> paddingOwnerKeys) {
        if (!isPaddingFieldNameAndType(d)) {
            return false;
        }
        if (d.ownerKey() != null && paddingOwnerKeys.contains(d.ownerKey())) {
            return true;
        }
        var owner = d.ownerFqName();
        if (owner == null) return false;
        var simpleOwner = Program.simpleName(owner);
        return simpleOwner.endsWith("Pad") || simpleOwner.endsWith("Padding");
    }

    private static boolean isPaddingFieldNameAndType(DeclFact d) {
        if (d.kind() != DeclKind.FIELD || d.fieldType() == null || !d.fieldType().isPrimitive()) {
            return false;
        }
        return PADDING_FIELD_NAME.matcher(d.name()).matches();
    }

    private static void collectJunitReflectiveMemberRefs(Program program, DeclFact d, Set<String> refs) {
        var ownerFq = Program.isTypeDecl(d.kind()) ? d.fqName() : d.ownerFqName();
        if (ownerFq == null || ownerFq.isEmpty()) return;
        for (var a : d.annotations()) {
            var sn = a.simpleName();
            if (!sn.equals("MethodSource") && !sn.equals("FieldSource")
                    && !sn.equals("EnabledIf") && !sn.equals("DisabledIf")) {
                continue;
            }
            if (a.stringArgs().isEmpty() && sn.equals("MethodSource")) {
                addJunitRefForHierarchy(program, ownerFq, d.name(), refs);
                continue;
            }
            for (var raw : a.stringArgs()) {
                var cleaned = raw.trim();
                var paren = cleaned.indexOf('(');
                if (paren >= 0) cleaned = cleaned.substring(0, paren);
                if (cleaned.isEmpty()) continue;
                var hash = cleaned.indexOf('#');
                if (hash >= 0) {
                    var targetClass = cleaned.substring(0, hash).replace('$', '.');
                    var targetMember = cleaned.substring(hash + 1);
                    if (!targetMember.isEmpty()) {
                        addJunitRefForHierarchy(program, targetClass, targetMember, refs);
                    }
                } else {
                    addJunitRefForHierarchy(program, ownerFq, cleaned, refs);
                }
            }
        }
    }

    private static void addJunitRefForHierarchy(Program program, String startFq, String memberName, Set<String> refs) {
        for (var cur : program.supertypeClosure(startFq)) {
            refs.add(cur + "#" + memberName);
        }
    }

    private static boolean isJunitReflectiveMember(DeclFact d, Set<String> junitMethodRefs) {
        if (junitMethodRefs.isEmpty() || (d.kind() != DeclKind.METHOD && d.kind() != DeclKind.FIELD)) {
            return false;
        }
        return d.ownerFqName() != null && junitMethodRefs.contains(d.ownerFqName() + "#" + d.name());
    }

    private static Map<String, List<Pos>> buildUnusedSuppressSpans(Program program) {
        Map<String, List<Pos>> byFile = new HashMap<>();
        for (var fe : program.filesByPath.values()) {
            var annos = fe.file().suppressAnnotations();
            if (annos.isEmpty()) continue;
            List<Pos> spans = null;
            for (SuppressAnnotationFact sa : annos) {
                if (containsUnusedSuppressValue(sa.values())) {
                    if (spans == null) {
                        spans = new ArrayList<>();
                    }
                    spans.add(sa.coversPos());
                }
            }
            if (spans != null) {
                byFile.put(fe.file().path(), spans);
            }
        }
        return byFile;
    }

    private static boolean containsUnusedSuppressValue(List<String> values) {
        for (String v : values) {
            if (UNUSED_SUPPRESS_VALUES.contains(v)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSuppressUnused(Map<String, List<Pos>> unusedSuppressSpans, DeclFact d) {
        if (unusedSuppressSpans.isEmpty()) return false;
        List<Pos> spans = unusedSuppressSpans.get(d.pos().file());
        if (spans == null) return false;
        int start = d.pos().startOffset();
        for (Pos span : spans) {
            if (start >= span.startOffset() && start <= span.endOffset()) {
                return true;
            }
        }
        return false;
    }
}
