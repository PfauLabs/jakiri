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

    private static final Set<String> UNUSED_SUPPRESS_VALUES = Set.of(
            "unused",
            "all",
            "UnusedVariable",
            "UnusedMethod",
            "UnusedNestedClass",
            "UnusedDeclaration"
    );


    private static final Set<String> DI_SCOPE_ANNOTATIONS = Set.of(
            "javax.inject.Singleton",
            "jakarta.inject.Singleton"
    );

    private record DeclMetadata(
            Set<String> paddingOwnerKeys,
            Set<String> junitMethodRefs
    ) {}

    static Set<String> computeRoots(Program program) {
        var roots = new LinkedHashSet<String>();
        var namedRootClasses = collectNamedRootClasses(program.facts);
        var meta = scanDeclMetadata(program);
        var unusedSuppressSpans = buildUnusedSuppressSpans(program);

        for (var entry : program.declsByKey.values()) {
            classifyRoot(program, entry, namedRootClasses, meta, unusedSuppressSpans, roots);
        }
        return roots;
    }

    private static Set<String> collectNamedRootClasses(ProgramFacts facts) {
        var ext = facts.externalRefs();
        var named = new HashSet<String>();
        named.addAll(facts.mainClasses());
        named.addAll(facts.manifestClasses());
        named.addAll(ext.serviceProviders());
        named.addAll(ext.resourceFqNames());
        named.addAll(ext.stringLiteralFqNames());
        for (var u : facts.units()) {
            named.addAll(u.jpmsServiceProviders());
        }
        return named;
    }

    /**
     * Single fused scan collecting: (1) classes with >= 4 primitive JVM cache-line padding fields,
     * and (2) JUnit reflective member references.
     */
    private static DeclMetadata scanDeclMetadata(Program program) {
        var paddingCounts = new HashMap<String, Integer>();
        var junitMethodRefs = new HashSet<String>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (d.ownerKey() != null && isPaddingFieldNameAndType(d)) {
                paddingCounts.merge(d.ownerKey(), 1, Integer::sum);
            }
            if (!d.annotations().isEmpty()) {
                collectJunitReflectiveMemberRefs(program, d, junitMethodRefs);
            }
        }
        var paddingOwnerKeys = new HashSet<String>();
        for (var e : paddingCounts.entrySet()) {
            if (e.getValue() >= 4) {
                paddingOwnerKeys.add(e.getKey());
            }
        }
        return new DeclMetadata(paddingOwnerKeys, junitMethodRefs);
    }

    private static void classifyRoot(
            Program program,
            DeclEntry entry,
            Set<String> namedRootClasses,
            DeclMetadata meta,
            Map<String, List<Pos>> unusedSuppressSpans,
            Set<String> roots
    ) {
        var u = entry.unit();
        var d = entry.decl();
        var ext = program.facts.externalRefs();

        // 1-3: tests, main(), published/external API, generated code
        if (u.isTest()
                || (d.body() != null && (d.body().isTestMethod() || d.body().isMainMethod()))
                || program.isExternalApi(entry)
                || d.isGenerated()) {
            roots.add(d.key());
            if (!u.isTest() && Program.isTypeDecl(d.kind())
                    && (namedRootClasses.contains(d.fqName())
                            || hasFrameworkRootAnnotation(program, u, d)
                            || implementsFrameworkEntrySupertype(program, d))) {
                rootTypeAndPublicMembers(program, d.key(), roots);
            }
            return;
        }

        // 4. Named by mainClass, AndroidManifest, META-INF/services, resources, string literals, JPMS provides
        if (Program.isTypeDecl(d.kind()) && namedRootClasses.contains(d.fqName())) {
            rootTypeAndPublicMembers(program, d.key(), roots);
            return;
        }

        // 5. Cross-language references (compiled Kotlin/Groovy/Scala bytecode and source identifiers)
        if ((Program.isTypeDecl(d.kind()) && ext.bytecodeTypes().contains(d.fqName()))
                || ext.bytecodeMethods().contains(d.key())
                || ext.bytecodeFields().contains(d.key())
                || (!ext.otherLangIdentifiers().isEmpty() && ext.otherLangIdentifiers().contains(d.name()))) {
            roots.add(d.key());
            if (Program.isTypeDecl(d.kind())
                    && (hasFrameworkRootAnnotation(program, u, d)
                            || implementsFrameworkEntrySupertype(program, d))) {
                rootTypeAndPublicMembers(program, d.key(), roots);
            }
            return;
        }

        // 6. Framework annotations (Spring, Jakarta EE, Quarkus, Micronaut, Kora, JUnit, JPA, JAX-RS, etc.)
        if (hasFrameworkRootAnnotation(program, u, d)) {
            roots.add(d.key());
            if (Program.isTypeDecl(d.kind())) {
                rootTypeAndPublicMembers(program, d.key(), roots);
            }
            return;
        }

        // 7. Classes implementing ServiceLoader/Gradle Plugin/Servlet/Spring interfaces from external libs
        if (Program.isTypeDecl(d.kind()) && implementsFrameworkEntrySupertype(program, d)) {
            rootTypeAndPublicMembers(program, d.key(), roots);
            return;
        }

        // 8. Standard @SuppressWarnings("unused"), JVM cache-line padding fields, and JUnit reflective refs
        if (hasSuppressUnused(unusedSuppressSpans, d)
                || isCacheLinePaddingField(d, meta.paddingOwnerKeys())
                || isJunitReflectiveMember(d, meta.junitMethodRefs())) {
            roots.add(d.key());
        }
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
            var ownerDecl = owner.decl();
            if (ownerDecl.visibility() == Visibility.PROTECTED) {
                var enclosingKey = ownerDecl.ownerKey();
                if (enclosingKey != null) {
                    var enclosing = program.declsByKey.get(enclosingKey);
                    if (enclosing != null && enclosing.decl().isFinal()) {
                        return false;
                    }
                }
            } else if (ownerDecl.visibility() != Visibility.PUBLIC) {
                return false;
            }
            ownerKey = ownerDecl.ownerKey();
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

    private static boolean hasFrameworkRootAnnotation(Program program, UnitFacts u, DeclFact d) {
        var entries = program.models.roots().entryAnnotations();
        if (entries.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        var daggerOrGuice = program.hasDaggerOrGuice(u);
        for (var a : d.annotations()) {
            if (daggerOrGuice && program.annotationMatchesAny(a, DI_SCOPE_ANNOTATIONS)) {
                continue;
            }
            if (program.annotationMatchesAny(a, entries)) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsFrameworkEntrySupertype(Program program, DeclFact d) {
        var entrySupers = program.models.roots().entrySupertypes();
        if (entrySupers.isEmpty()) {
            return false;
        }
        for (var sup : program.supertypeClosure(d.fqName())) {
            if (!sup.equals(d.fqName()) && entrySupers.matches(sup)) {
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
        var memberRefAnnos = program.models.test().memberRefAnnotations();
        if (memberRefAnnos.isEmpty()) {
            return;
        }
        for (var a : d.annotations()) {
            var sn = a.simpleName();
            if (!memberRefAnnos.contains(sn) && !memberRefAnnos.contains(a.fqName())) {
                continue;
            }
            if (a.stringArgs().isEmpty() && (sn.equals("MethodSource") || sn.equals("FieldSource"))) {
                addJunitRefForOwnerAndEnclosing(program, ownerFq, d.name(), refs);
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
                    addJunitRefForOwnerAndEnclosing(program, ownerFq, cleaned, refs);
                }
            }
        }
    }

    private static void addJunitRefForOwnerAndEnclosing(
            Program program,
            String startFq,
            String memberName,
            Set<String> refs
    ) {
        var curFq = startFq;
        var seenOwners = new HashSet<String>();
        while (curFq != null && !curFq.isEmpty() && seenOwners.add(curFq)) {
            addJunitRefForHierarchy(program, curFq, memberName, refs);
            var ownerEntry = program.declsByKey.get(curFq);
            if (ownerEntry == null) {
                break;
            }
            curFq = ownerEntry.decl().ownerFqName();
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
