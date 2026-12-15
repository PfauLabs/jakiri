package io.github.onemorelint.jakiri.core;

import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Closed-world root resolution for Java builds: published APIs (respecting JPMS {@code module-info.java}),
 * {@code main}, ServiceLoader SPI, Spring/Jakarta/Quarkus/Micronaut/JPA/Jackson/Android annotations,
 * Dagger/Guice awareness, reflection/resource references, and tests.
 */
final class UnwiredRoots {
    private static final Set<String> INERT_ANNOTATION_PACKAGES = Set.of(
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

    private UnwiredRoots() {}

    static Set<String> computeRoots(Program program) {
        Set<String> roots = new TreeSet<>();
        ProgramFacts facts = program.facts;
        ExternalRefs ext = facts.externalRefs();

        Set<String> namedRootClasses = new TreeSet<>();
        namedRootClasses.addAll(facts.mainClasses());
        namedRootClasses.addAll(facts.manifestClasses());
        namedRootClasses.addAll(ext.serviceProviders());
        namedRootClasses.addAll(ext.resourceFqNames());
        namedRootClasses.addAll(ext.stringLiteralFqNames());
        for (UnitFacts u : facts.units()) {
            namedRootClasses.addAll(u.jpmsServiceProviders());
        }

        // Identify project-local annotations that are NOT meta-annotated by any framework
        Set<String> inertProjectAnnotations = findInertProjectAnnotations(program);

        // Precompute classes containing a JVM cache-line padding block (>= 4 primitive pN/padN fields)
        Set<String> paddingOwnerKeys = findCacheLinePaddingOwners(program);

        // Precompute methods/fields referenced by string in JUnit @MethodSource/@FieldSource/@EnabledIf/@DisabledIf
        Set<String> junitMethodRefs = findJunitReflectiveMemberRefs(program);

        for (DeclEntry entry : program.declsByKey.values()) {
            UnitFacts u = entry.unit();
            DeclFact d = entry.decl();

            // 1. Test units and test methods are roots (they drive execution of tests)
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
            if (isPublishedApi(program, entry)) {
                roots.add(d.key());
                continue;
            }

            // 4. Classes named by mainClass, AndroidManifest, META-INF/services, resources, string literals, JPMS provides
            if (Program.isTypeDecl(d.kind()) && namedRootClasses.contains(d.fqName())) {
                rootTypeAndPublicMembers(program, d.key(), roots);
                continue;
            }

            // 5. Cross-language references (Kotlin/Groovy/Scala sources mentioning simple name)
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
            if (hasSuppressUnused(program, d)
                    || isCacheLinePaddingField(d, paddingOwnerKeys)
                    || isJunitReflectiveMember(d, junitMethodRefs)) {
                roots.add(d.key());
            }
        }

        // References from generated files or tests that target production decls:
        // note that test references are NOT added as production roots here so we can distinguish
        // test-only production code cleanly, EXCEPT test units themselves are already in `roots`
        // wait: if test units are in `roots`, BFS follows test refs into production code, meaning
        // production code tested by unit tests stays live (just like kotachi does for unwired-code,
        // avoiding FPs on helpers tested directly!). Let's keep that consistent with kotachi.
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
            return owner != null && !owner.decl().isFinal() && isPublishedApi(program, owner);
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

    private static Set<String> findInertProjectAnnotations(Program program) {
        Set<String> inert = new TreeSet<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.ANNOTATION) {
                continue;
            }
            boolean hasMetaFramework = false;
            boolean runtimeRetention = false;
            for (AnnotationFact a : d.annotations()) {
                if (a.fqName().equals("java.lang.annotation.Retention")) {
                    // Conservatively assume runtime if args mention RUNTIME or empty
                    runtimeRetention = true;
                } else if (!isInertAnnotationFq(a.fqName())) {
                    hasMetaFramework = true;
                }
            }
            if (!hasMetaFramework && !runtimeRetention) {
                inert.add(d.fqName());
            }
        }
        return inert;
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
        if (fq.equals("Override") || fq.equals("Deprecated") || fq.equals("SuppressWarnings")
                || fq.equals("FunctionalInterface") || fq.equals("SafeVarargs")
                || fq.equals("Nullable") || fq.equals("NonNull") || fq.equals("NotNull")) {
            return true;
        }
        for (String pkg : INERT_ANNOTATION_PACKAGES) {
            if (fq.equals(pkg) || fq.startsWith(pkg + ".")) {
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

    private static Set<String> findCacheLinePaddingOwners(Program program) {
        var counts = new java.util.TreeMap<String, Integer>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (d.ownerKey() != null && isPaddingFieldNameAndType(d)) {
                counts.merge(d.ownerKey(), 1, Integer::sum);
            }
        }
        var owners = new TreeSet<String>();
        for (var e : counts.entrySet()) {
            if (e.getValue() >= 4) {
                owners.add(e.getKey());
            }
        }
        return owners;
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
        var dot = owner.lastIndexOf('.');
        var simpleOwner = dot >= 0 ? owner.substring(dot + 1) : owner;
        return simpleOwner.endsWith("Pad") || simpleOwner.endsWith("Padding");
    }

    private static boolean isPaddingFieldNameAndType(DeclFact d) {
        if (d.kind() != DeclKind.FIELD || d.fieldType() == null || !d.fieldType().isPrimitive()) {
            return false;
        }
        var n = d.name();
        return n.matches("(?:p|pad|padding|b|l)[0-9]+") || n.equals("pad") || n.equals("padding");
    }

    private static Set<String> findJunitReflectiveMemberRefs(Program program) {
        var refs = new TreeSet<String>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            var ownerFq = Program.isTypeDecl(d.kind()) ? d.fqName() : d.ownerFqName();
            if (ownerFq == null || ownerFq.isEmpty()) continue;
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
        return refs;
    }

    private static void addJunitRefForHierarchy(Program program, String startFq, String memberName, Set<String> refs) {
        var visited = new TreeSet<String>();
        var queue = new java.util.ArrayDeque<String>();
        queue.add(startFq);
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            if (!visited.add(cur)) continue;
            refs.add(cur + "#" + memberName);
            var typeEntry = program.declsByKey.get(cur);
            if (typeEntry != null) {
                for (var sup : typeEntry.decl().supertypes()) {
                    queue.add(sup);
                }
            }
        }
    }

    private static boolean isJunitReflectiveMember(DeclFact d, Set<String> junitMethodRefs) {
        if (d.kind() != DeclKind.METHOD && d.kind() != DeclKind.FIELD) {
            return false;
        }
        return d.ownerFqName() != null && junitMethodRefs.contains(d.ownerFqName() + "#" + d.name());
    }

    private static boolean hasSuppressUnused(Program program, DeclFact d) {
        Program.FileEntry fe = program.filesByPath.get(d.pos().file());
        if (fe == null) return false;
        for (SuppressAnnotationFact sa : fe.file().suppressAnnotations()) {
            if (sa.values().contains("unused") || sa.values().contains("all")
                    || sa.values().contains("UnusedVariable") || sa.values().contains("UnusedMethod")
                    || sa.values().contains("UnusedNestedClass") || sa.values().contains("UnusedDeclaration")) {
                if (d.pos().startOffset() >= sa.coversPos().startOffset()
                        && d.pos().startOffset() <= sa.coversPos().endOffset()) {
                    return true;
                }
            }
        }
        return false;
    }
}
