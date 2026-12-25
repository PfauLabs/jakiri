package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.SuppressAnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/// Closed-world root resolution for Java builds: published APIs (respecting JPMS `module-info.java`),
/// `main`, ServiceLoader SPI, Spring/Jakarta/Quarkus/Micronaut/JPA/Jackson/Android annotations,
/// Dagger/Guice awareness, reflection/resource references, and tests.
@UtilityClass
final class UnwiredRoots {
    private static final Set<String> UNUSED_SUPPRESS_VALUES =
            Set.of("unused", "all", "UnusedVariable", "UnusedMethod", "UnusedNestedClass", "UnusedDeclaration");

    private static final Set<String> DI_SCOPE_ANNOTATIONS =
            Set.of("javax.inject.Singleton", "jakarta.inject.Singleton");

    /// The FXML loader fills such fields and calls such methods by the names in the `.fxml` file.
    private static final String JAVAFX_FXML = "javafx.fxml.FXML";

    static Set<String> computeRoots(Program program) {
        var roots = new LinkedHashSet<String>();
        var namedRootClasses = collectNamedRootClasses(program.facts);
        var paddingOwnerKeys = scanPaddingOwners(program);
        var unusedSuppressSpans = buildUnusedSuppressSpans(program);

        for (var entry : program.declsByKey.values()) {
            classifyRoot(program, entry, namedRootClasses, paddingOwnerKeys, unusedSuppressSpans, roots);
        }
        seedPackageAndModuleInfoRoots(program, roots);
        return roots;
    }

    private static void seedPackageAndModuleInfoRoots(Program program, Set<String> roots) {
        for (var u : program.facts.units()) {
            for (var r : u.references()) {
                if (r.fromDeclKey() == null
                        && (r.kind() == RefKind.ANNOTATION || r.kind() == RefKind.TYPE)
                        && isPackageOrModuleInfoFile(r.pos().file())
                        && program.declsByKey.containsKey(r.targetKey())) {
                    roots.add(r.targetKey());
                }
            }
        }
    }

    private static boolean isPackageOrModuleInfoFile(String file) {
        var norm = file.replace('\\', '/');
        return norm.equals("package-info.java")
                || norm.equals("module-info.java")
                || norm.endsWith("/package-info.java")
                || norm.endsWith("/module-info.java");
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

    /// Collects classes with >= 4 primitive JVM cache-line padding fields.
    private static Set<String> scanPaddingOwners(Program program) {
        var paddingCounts = new HashMap<String, Integer>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (d.ownerKey() != null && Program.isPrimitivePaddingField(d)) {
                paddingCounts.merge(d.ownerKey(), 1, Integer::sum);
            }
        }
        var paddingOwnerKeys = new HashSet<String>();
        for (var e : paddingCounts.entrySet()) {
            if (e.getValue() >= 4) {
                paddingOwnerKeys.add(e.getKey());
            }
        }
        return paddingOwnerKeys;
    }

    private static void classifyRoot(
            Program program,
            DeclEntry entry,
            Set<String> namedRootClasses,
            Set<String> paddingOwnerKeys,
            Map<String, List<Pos>> unusedSuppressSpans,
            Set<String> roots) {
        var u = entry.unit();
        var d = entry.decl();
        var ext = program.facts.externalRefs();

        // 1-3: tests, main(), published/external API, generated code
        if (u.isTest()
                || (d.body() != null && (d.body().isTestMethod() || d.body().isMainMethod()))
                || program.isExternalApi(entry)
                || d.isGenerated()) {
            roots.add(d.key());
            if (!u.isTest() && Program.isTypeDecl(d.kind())) {
                rootFrameworkType(program, u, d, namedRootClasses, roots);
            }
            return;
        }

        // 4. Cross-language references (compiled Kotlin/Groovy/Scala bytecode and source identifiers)
        if ((Program.isTypeDecl(d.kind()) && ext.bytecodeTypes().contains(d.fqName()))
                || ext.bytecodeMethods().contains(d.key())
                || ext.bytecodeFields().contains(d.key())
                || (!ext.otherLangIdentifiers().isEmpty()
                        && ext.otherLangIdentifiers().contains(d.name()))) {
            roots.add(d.key());
            if (Program.isTypeDecl(d.kind())) {
                rootFrameworkType(program, u, d, namedRootClasses, roots);
            }
            return;
        }

        // 5-7: named root classes, framework entry/instantiated annotations, and entry supertypes
        if (Program.isTypeDecl(d.kind()) && rootFrameworkType(program, u, d, namedRootClasses, roots)) {
            return;
        }
        if (hasFrameworkRootAnnotation(program, u, d)) {
            roots.add(d.key());
            return;
        }

        // Bukkit asks each class of an event for its listeners by the name of this method.
        if (d.name().equals("getHandlerList")
                && d.isStatic()
                && d.ownerFqName() != null
                && program.supertypeClosure(d.ownerFqName()).contains("org.bukkit.event.Event")) {
            roots.add(d.key());
            return;
        }

        // 8. Standard @SuppressWarnings("unused") and JVM cache-line padding fields
        if (hasSuppressUnused(unusedSuppressSpans, d) || isCacheLinePaddingField(d, paddingOwnerKeys)) {
            roots.add(d.key());
        }
    }

    private static boolean rootFrameworkType(
            Program program, UnitFacts u, DeclFact d, Set<String> namedRootClasses, Set<String> roots) {
        if (namedRootClasses.contains(d.fqName())
                || hasFrameworkRootAnnotation(program, u, d)
                || implementsFrameworkEntrySupertype(program, d)) {
            rootTypeAndPublicMembers(program, d.key(), roots);
            return true;
        }
        if (hasFrameworkInstantiatedAnnotation(program, u, d)) {
            rootTypeAndConstructors(program, d.key(), roots);
            return true;
        }
        return false;
    }

    static boolean isPublishedApi(Program program, DeclEntry entry) {
        return isDirectlyPublished(program, entry) || isMemberReExportedViaSubtype(program, entry.decl());
    }

    private static boolean isDirectlyPublished(Program program, DeclEntry entry) {
        var d = entry.decl();
        if (!isUnitPackagePublished(program, entry.unit(), d.packageName())) {
            return false;
        }
        if (d.visibility() == Visibility.PUBLIC) {
            return isOwnerAccessible(program, d);
        }
        var ownerKey = d.ownerKey();
        if (d.visibility() == Visibility.PROTECTED && ownerKey != null) {
            var owner = program.declsByKey.get(ownerKey);
            return owner != null && !owner.decl().isFinal() && isPublishedType(program, owner);
        }
        return false;
    }

    private static boolean isUnitPackagePublished(Program program, UnitFacts u, String packageName) {
        var moduleExposed = u.isLibrary() || program.facts.usedByExcluded().contains(u.projectPath());
        if (!moduleExposed) {
            return false;
        }
        // Respect JPMS module-info.java exports: unexported public types are internal!
        return !u.hasModuleInfo() || u.jpmsExportedPackages().contains(packageName);
    }

    private static boolean isPublishedType(Program program, DeclEntry typeEntry) {
        return Program.isTypeDecl(typeEntry.decl().kind()) && isDirectlyPublished(program, typeEntry);
    }

    private static boolean isMemberReExportedViaSubtype(Program program, DeclFact d) {
        var ownerKey = d.ownerKey();
        if ((d.visibility() != Visibility.PUBLIC && d.visibility() != Visibility.PROTECTED)
                || ownerKey == null
                || Program.isTypeDecl(d.kind())
                || d.kind() == DeclKind.CONSTRUCTOR) {
            return false;
        }
        var ownerEntry = program.declsByKey.get(ownerKey);
        if (ownerEntry == null) {
            return false;
        }
        var ownerDecl = ownerEntry.decl();
        // JLS §8.4.8.2: interface static methods are not inherited by subtypes.
        if (ownerDecl.kind() == DeclKind.INTERFACE && d.kind() == DeclKind.METHOD && d.isStatic()) {
            return false;
        }
        var directSubs = program.implementorsBySuperFq.get(ownerDecl.fqName());
        if (directSubs == null || directSubs.isEmpty()) {
            return false;
        }
        var needNonFinalClass = d.visibility() == Visibility.PROTECTED;
        var visited = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        visited.add(ownerDecl.fqName());
        enqueueSubtypes(directSubs, visited, queue);
        while (!queue.isEmpty()) {
            var subFq = queue.remove();
            var subEntry = program.declsByKey.get(subFq);
            if (subEntry != null) {
                var subDecl = subEntry.decl();
                if (isPublishedType(program, subEntry)
                        && (!needNonFinalClass || (subDecl.kind() == DeclKind.CLASS && !subDecl.isFinal()))) {
                    return true;
                }
            }
            var nextSubs = program.implementorsBySuperFq.get(subFq);
            if (nextSubs != null) {
                enqueueSubtypes(nextSubs, visited, queue);
            }
        }
        return false;
    }

    private static void enqueueSubtypes(Set<String> subs, Set<String> visited, ArrayDeque<String> queue) {
        for (var subFq : subs) {
            if (!subFq.startsWith("<anonymous>@") && visited.add(subFq)) {
                queue.add(subFq);
            }
        }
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

    private static void rootTypeAndConstructors(Program program, String typeKey, Set<String> roots) {
        roots.add(typeKey);
        for (DeclEntry m : program.declsByOwner.getOrDefault(typeKey, List.of())) {
            if (m.decl().kind() == DeclKind.CONSTRUCTOR) {
                roots.add(m.decl().key());
            }
        }
    }

    private static boolean hasFrameworkRootAnnotation(Program program, UnitFacts u, DeclFact d) {
        return matchesFrameworkAnnotation(program, u, d, program.models.roots().entryAnnotations());
    }

    private static boolean hasFrameworkInstantiatedAnnotation(Program program, UnitFacts u, DeclFact d) {
        return matchesFrameworkAnnotation(program, u, d, program.models.roots().instantiatedAnnotations());
    }

    private static boolean matchesFrameworkAnnotation(Program program, UnitFacts u, DeclFact d, FqMatcher matcher) {
        if (matcher.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        if (d.annotations().stream().anyMatch(a -> a.fqName().equals(JAVAFX_FXML))) {
            return true;
        }
        var daggerOrGuice = program.hasDaggerOrGuice(u);
        for (var a : d.annotations()) {
            if (daggerOrGuice && program.annotationMatchesAny(a, DI_SCOPE_ANNOTATIONS)) {
                continue;
            }
            if (program.annotationMatchesAny(a, matcher)) {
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
        if (!Program.isPrimitivePaddingField(d)) {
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
