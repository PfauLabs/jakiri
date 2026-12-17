package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.deslop.jvm.model.LibraryModels;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Deterministic, sorted whole-program index built from {@link ProgramFacts}.
 * Order-sensitive collections use sorted {@link LinkedHashMap}/{@link TreeSet} for byte-identical
 * ordering while pure lookup tables use {@link HashMap}/{@link HashSet} for O(1) access.
 */
public final class Program {
    public record DeclEntry(UnitFacts unit, DeclFact decl) {}

    public record FileEntry(UnitFacts unit, FileFact file) {}

    public final ProgramFacts facts;
    public final LibraryModels models;
    public final Map<String, DeclEntry> declsByKey;
    public final Map<String, List<DeclEntry>> declsByOwner;
    public final Map<String, FileEntry> filesByPath;
    public final List<DeclEntry> prodDecls;
    public final Map<String, List<RefFact>> refsByTarget;
    public final Map<String, List<CallFact>> callsByTarget;
    public final Map<String, Set<String>> implementorsBySuperFq;
    public final Map<String, Set<String>> overridesBySuperKey;
    public final Map<String, ClassStructureFact> classStructuresByKey;
    public final Set<String> instantiatedTypeFqNames;
    public final Set<String> mockedTypeFqNames;
    public final Set<String> allProdPackages;
    public final Set<String> configClassFqNames = new TreeSet<>();
    private final Set<String> directConfigClassFqNames = new HashSet<>();
    private final Set<String> liveKeys = new HashSet<>();
    public final Set<String> rootKeys = new LinkedHashSet<>();
    private final Map<String, Boolean> externalApiCache = new HashMap<>();
    private final Map<String, Set<String>> supertypeClosureCache = new HashMap<>();
    private final Map<String, Boolean> reflectiveUnitCache = new HashMap<>();
    private final Map<String, Boolean> diUnitCache = new HashMap<>();
    private final Map<String, Set<String>> projectMetaCache = new HashMap<>();

    private Program(
            ProgramFacts facts,
            LibraryModels models,
            Map<String, FileEntry> filesByPath,
            Map<String, DeclEntry> declsByKey,
            List<DeclEntry> prodDecls,
            Map<String, List<DeclEntry>> declsByOwner,
            Map<String, List<RefFact>> refsByTarget,
            Map<String, List<CallFact>> callsByTarget,
            Map<String, Set<String>> implementorsBySuperFq,
            Map<String, Set<String>> overridesBySuperKey,
            Map<String, ClassStructureFact> classStructuresByKey,
            Set<String> instantiatedTypeFqNames,
            Set<String> mockedTypeFqNames,
            Set<String> allProdPackages
    ) {
        this.facts = facts;
        this.models = models;
        this.filesByPath = filesByPath;
        this.declsByKey = declsByKey;
        this.prodDecls = prodDecls;
        this.declsByOwner = declsByOwner;
        this.refsByTarget = refsByTarget;
        this.callsByTarget = callsByTarget;
        this.implementorsBySuperFq = implementorsBySuperFq;
        this.overridesBySuperKey = overridesBySuperKey;
        this.classStructuresByKey = classStructuresByKey;
        this.instantiatedTypeFqNames = instantiatedTypeFqNames;
        this.mockedTypeFqNames = mockedTypeFqNames;
        this.allProdPackages = allProdPackages;
    }

    public static Program build(ProgramFacts facts, LibraryModels models) {
        var resolvedModels = java.util.Objects.requireNonNull(models, "models");
        var fileEstimate = 0;
        var declEstimate = 0;
        for (var u : facts.units()) {
            fileEstimate += u.files().size();
            declEstimate += u.declarations().size();
        }
        var acc = new IndexAccumulator(fileEstimate, declEstimate);
        for (var u : facts.units()) {
            acc.indexUnit(u);
        }
        for (var e : facts.externalRefs().bytecodeImplementorsBySuperFq().entrySet()) {
            acc.implementorsBySuperFq.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).addAll(e.getValue());
        }

        var filesByPath = sortToLinkedMap(acc.tempFiles);
        var declsByKey = sortToLinkedMap(acc.tempDecls);
        var prod = collectProductionDecls(declsByKey, filesByPath);

        var p = new Program(
                facts,
                resolvedModels,
                filesByPath,
                declsByKey,
                Collections.unmodifiableList(prod),
                acc.declsByOwner,
                acc.refsByTarget,
                acc.callsByTarget,
                acc.implementorsBySuperFq,
                acc.overridesBySuperKey,
                acc.classStructuresByKey,
                acc.instantiatedTypeFqNames,
                acc.mockedTypeFqNames,
                acc.prodPackages
        );

        p.populateModelDerivedIndices();

        // Compute liveness from closed-world entry roots
        p.rootKeys.addAll(UnwiredRoots.computeRoots(p));
        p.computeLiveness(acc.refsBySourceDecl);
        return p;
    }

    private void populateModelDerivedIndices() {
        var cfg = models.config();
        var mockAnnos = models.test().mockAnnotations();
        for (var entry : declsByKey.values()) {
            var d = entry.decl();
            if (isTypeDecl(d.kind())) {
                if (isDirectConfigType(d, cfg)) {
                    directConfigClassFqNames.add(d.fqName());
                    if (!entry.unit().isTest()) {
                        configClassFqNames.add(d.fqName());
                    }
                }
            } else if (d.kind() == DeclKind.FIELD) {
                if (d.fieldType() != null && !d.fieldType().fqName().isEmpty()
                        && hasMatchingAnnotation(d, mockAnnos)) {
                    mockedTypeFqNames.add(d.fieldType().fqName());
                }
            }
        }
        if (!directConfigClassFqNames.isEmpty()) {
            for (var entry : declsByKey.values()) {
                var d = entry.decl();
                if (isTypeDecl(d.kind()) && !entry.unit().isTest() && isNestedInConfigClass(d)) {
                    configClassFqNames.add(d.fqName());
                }
            }
        }
    }

    private boolean isDirectConfigType(DeclFact d, LibraryModels.ConfigSection cfg) {
        if (hasMatchingAnnotation(d, cfg.annotations())) {
            return true;
        }
        var name = d.name();
        return (name.endsWith("Properties") || name.endsWith("Config") || name.endsWith("Settings"))
                && hasMatchingAnnotation(d, cfg.namedComponentAnnotations());
    }

    public boolean isConfigClass(DeclFact d) {
        return d != null && directConfigClassFqNames.contains(d.fqName());
    }

    public boolean hasConfigFieldAnnotation(DeclFact field) {
        return hasMatchingAnnotation(field, models.config().fieldAnnotations());
    }

    public boolean hasReflectiveSerializer(UnitFacts unit) {
        return reflectiveUnitCache.computeIfAbsent(
                unit.unitId(),
                k -> models.hasReflectiveSerializer(unit.externalArtifacts(), unit.classpathJarNames())
        );
    }

    boolean hasDaggerOrGuice(UnitFacts unit) {
        return diUnitCache.computeIfAbsent(
                unit.unitId(),
                k -> models.hasDiContainer(unit.externalArtifacts(), unit.classpathJarNames())
        );
    }

    private static final FqMatcher DIAGNOSTIC_IGNORED_ANNOTATIONS = FqMatcher.compile(Set.of(
            "java.lang.*",
            "javax.annotation.Nullable",
            "javax.annotation.Nonnull",
            "javax.annotation.CheckForNull",
            "jakarta.annotation.Nullable",
            "jakarta.annotation.Nonnull",
            "org.jspecify.annotations.*",
            "org.jetbrains.annotations.*",
            "edu.umd.cs.findbugs.annotations.*",
            "org.checkerframework.*",
            "com.google.errorprone.annotations.*",
            "lombok.*",
            "org.springframework.lang.*",
            "jakarta.validation.constraints.*",
            "javax.validation.constraints.*",
            "io.swagger.*",
            "io.micrometer.core.annotation.*",
            "io.micrometer.observation.annotation.*",
            "io.opentelemetry.instrumentation.annotations.*",
            "org.springframework.transaction.annotation.*",
            "org.springframework.cache.annotation.*",
            "org.springframework.security.access.*"
    ));

    private static final Set<String> DIAGNOSTIC_IGNORED_SIMPLE_NAMES = Set.of(
            "Override", "Deprecated", "SuppressWarnings", "SafeVarargs", "FunctionalInterface",
            "Nullable", "NonNull", "Nonnull", "NotNull", "CheckForNull", "VisibleForTesting", "Beta"
    );

    public boolean hasMatchingAnnotation(DeclFact d, Set<String> targets) {
        if (targets.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        for (var a : d.annotations()) {
            if (annotationMatchesAny(a, targets)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasMatchingAnnotation(DeclFact d, FqMatcher matcher) {
        if (matcher.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        for (var a : d.annotations()) {
            if (annotationMatchesAny(a, matcher)) {
                return true;
            }
        }
        return false;
    }

    public boolean annotationMatchesAny(AnnotationFact a, Set<String> targets) {
        return targets.contains(a.fqName()) || matchesMeta(List.of(a.fqName()), a.metaAnnotationFqNames(), targets::contains);
    }

    boolean annotationMatchesAny(AnnotationFact a, FqMatcher matcher) {
        return matcher.matches(a.fqName()) || matchesMeta(List.of(a.fqName()), a.metaAnnotationFqNames(), matcher::matches);
    }

    public boolean hasMatchingParamAnnotation(ParamFact p, Set<String> targets) {
        if (targets.isEmpty() || p.annotationFqNames().isEmpty()) {
            return false;
        }
        for (var fq : p.annotationFqNames()) {
            if (targets.contains(fq)) {
                return true;
            }
        }
        return matchesMeta(p.annotationFqNames(), p.metaAnnotationFqNames(), targets::contains);
    }

    public List<String> customAnnotations(DeclFact d) {
        if (d.annotations().isEmpty()) {
            return List.of();
        }
        var entryAnnotations = models.roots().entryAnnotations();
        var instantiatedAnnotations = models.roots().instantiatedAnnotations();
        var proxyAnnotations = models.reflection().proxyTypeAnnotations();
        var found = new TreeSet<String>();
        for (var a : d.annotations()) {
            var fq = a.fqName();
            if (fq != null && !fq.isEmpty()
                    && !DIAGNOSTIC_IGNORED_ANNOTATIONS.matches(fq)
                    && !DIAGNOSTIC_IGNORED_SIMPLE_NAMES.contains(simpleName(fq))
                    && (entryAnnotations.isEmpty() || !annotationMatchesAny(a, entryAnnotations))
                    && (instantiatedAnnotations.isEmpty() || !annotationMatchesAny(a, instantiatedAnnotations))
                    && (proxyAnnotations.isEmpty() || !annotationMatchesAny(a, proxyAnnotations))) {
                found.add(fq);
            }
        }
        return List.copyOf(found);
    }

    private boolean matchesMeta(List<String> directFqs, List<String> metaFqs, Predicate<String> matcher) {
        return switch (models.metaAnnotationMode()) {
            case OFF -> false;
            case ALL -> {
                for (var meta : metaFqs) {
                    if (matcher.test(meta)) {
                        yield true;
                    }
                }
                yield false;
            }
            case PROJECT -> {
                for (var fq : directFqs) {
                    for (var resolved : projectMetaClosure(fq)) {
                        if (matcher.test(resolved)) {
                            yield true;
                        }
                    }
                }
                yield false;
            }
        };
    }

    Set<String> projectMetaClosure(String startFq) {
        var cached = projectMetaCache.get(startFq);
        if (cached != null) {
            return cached;
        }
        var declEntry = declsByKey.get(startFq);
        if (declEntry == null || declEntry.decl().kind() != DeclKind.ANNOTATION
                || declEntry.decl().annotations().isEmpty()) {
            var single = Set.of(startFq);
            projectMetaCache.put(startFq, single);
            return single;
        }
        var visited = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        visited.add(startFq);
        queue.add(startFq);
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var entry = declsByKey.get(cur);
            if (entry == null || entry.decl().kind() != DeclKind.ANNOTATION) {
                continue;
            }
            for (var meta : entry.decl().annotations()) {
                var mfq = meta.fqName();
                if (!mfq.startsWith("java.lang.annotation.") && visited.add(mfq)) {
                    queue.add(mfq);
                }
            }
        }
        var result = Collections.unmodifiableSet(visited);
        projectMetaCache.put(startFq, result);
        return result;
    }

    private static final class IndexAccumulator {
        final Map<String, FileEntry> tempFiles;
        final Map<String, DeclEntry> tempDecls;
        final Set<String> prodPackages = new TreeSet<>();
        final Map<String, List<DeclEntry>> declsByOwner = new HashMap<>();
        final Map<String, List<RefFact>> refsByTarget = new HashMap<>();
        final Map<String, List<CallFact>> callsByTarget = new HashMap<>();
        final Map<String, Set<String>> implementorsBySuperFq = new HashMap<>();
        final Map<String, Set<String>> overridesBySuperKey = new HashMap<>();
        final Map<String, ClassStructureFact> classStructuresByKey = new HashMap<>();
        final Set<String> instantiatedTypeFqNames = new HashSet<>();
        final Set<String> mockedTypeFqNames = new HashSet<>();
        final Map<String, List<RefFact>> refsBySourceDecl = new HashMap<>();

        IndexAccumulator(int fileEstimate, int declEstimate) {
            this.tempFiles = HashMap.newHashMap(fileEstimate);
            this.tempDecls = HashMap.newHashMap(declEstimate);
        }

        void indexUnit(UnitFacts u) {
            for (var f : u.files()) {
                var fe = new FileEntry(u, f);
                tempFiles.put(f.path(), fe);
                if (isProductionFile(fe) && !f.packageName().isEmpty()) {
                    prodPackages.add(f.packageName());
                }
            }
            for (var d : u.declarations()) {
                indexDecl(u, d);
            }
            for (var r : u.references()) {
                indexRef(r);
            }
            for (var c : u.calls()) {
                if (c.targetKey() != null) {
                    callsByTarget.computeIfAbsent(c.targetKey(), k -> new ArrayList<>()).add(c);
                }
                if (c.mockedTypeFqName() != null && !c.mockedTypeFqName().isEmpty()) {
                    mockedTypeFqNames.add(c.mockedTypeFqName());
                }
            }
            for (var cs : u.classStructures()) {
                classStructuresByKey.putIfAbsent(cs.classKey(), cs);
            }
        }

        private void indexDecl(UnitFacts u, DeclFact d) {
            var entry = new DeclEntry(u, d);
            if (tempDecls.putIfAbsent(d.key(), entry) != null) {
                return;
            }
            if (d.ownerKey() != null) {
                declsByOwner.computeIfAbsent(d.ownerKey(), k -> new ArrayList<>()).add(entry);
            }
            if (isTypeDecl(d.kind())) {
                for (var sup : d.supertypes()) {
                    implementorsBySuperFq.computeIfAbsent(sup, k -> new TreeSet<>()).add(d.fqName());
                }
            }
            for (var ov : d.overriddenKeys()) {
                overridesBySuperKey.computeIfAbsent(ov, k -> new TreeSet<>()).add(d.key());
            }
        }

        private void indexRef(RefFact r) {
            if (r.targetKey() != null) {
                refsByTarget.computeIfAbsent(r.targetKey(), k -> new ArrayList<>()).add(r);
                if (r.kind() == RefKind.ANONYMOUS_IMPL) {
                    var anonKey = "<anonymous>@" + r.pos().file() + ":" + r.pos().line() + ":" + r.pos().column();
                    implementorsBySuperFq.computeIfAbsent(r.targetKey(), k -> new TreeSet<>()).add(anonKey);
                }
                if (r.kind() == RefKind.OVERRIDE) {
                    var anonKey = "<anonymous>@" + r.pos().file() + ":" + r.pos().line() + ":" + r.pos().column();
                    overridesBySuperKey.computeIfAbsent(r.targetKey(), k -> new TreeSet<>()).add(anonKey);
                }
                if ((r.kind() == RefKind.NEW
                        || (r.kind() == RefKind.METHOD_REF && r.targetKey().contains("#<init>(")))
                        && r.targetOwnerFqName() != null && !r.targetOwnerFqName().isEmpty()) {
                    instantiatedTypeFqNames.add(r.targetOwnerFqName());
                }
            }
            if (r.fromDeclKey() != null) {
                refsBySourceDecl.computeIfAbsent(r.fromDeclKey(), k -> new ArrayList<>()).add(r);
            }
        }
    }

    private static <V> Map<String, V> sortToLinkedMap(Map<String, V> unsorted) {
        var entries = new ArrayList<>(unsorted.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        var sorted = LinkedHashMap.<String, V>newLinkedHashMap(entries.size());
        for (var e : entries) {
            sorted.put(e.getKey(), e.getValue());
        }
        return sorted;
    }

    private static List<DeclEntry> collectProductionDecls(
            Map<String, DeclEntry> declsByKey,
            Map<String, FileEntry> filesByPath
    ) {
        var prod = new ArrayList<DeclEntry>(declsByKey.size());
        for (var entry : declsByKey.values()) {
            if (!entry.unit().isTest()
                    && !entry.decl().isGenerated()
                    && !entry.decl().isSynthetic()) {
                var fe = filesByPath.get(entry.decl().pos().file());
                if (fe == null || isProductionFile(fe)) {
                    prod.add(entry);
                }
            }
        }
        return prod;
    }

    private void computeLiveness(Map<String, List<RefFact>> refsBySourceDecl) {
        var allGraphqlFields = collectAllGraphqlFields();
        Map<String, Set<String>> beanTargetsByName = null;
        Map<String, List<DeclEntry>> declsByAnnotation = null;
        var queriedMemberAnnos = new HashSet<String>();
        var queriedTypeAnnos = new HashSet<String>();
        Deque<String> queue = new ArrayDeque<>(rootKeys);
        liveKeys.addAll(rootKeys);

        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var entry = declsByKey.get(cur);
            if (entry == null) {
                continue;
            }
            var d = entry.decl();

            // If a member is live, its enclosing owner type is live
            enqueueIfPresent(d.ownerKey(), queue);
            if (isTypeDecl(d.kind())) {
                enqueueLiveTypeMembers(cur, entry, allGraphqlFields, queriedMemberAnnos, queue);
            }

            // Bidirectional override propagation
            for (var ovKey : overridesBySuperKey.getOrDefault(cur, Set.of())) {
                enqueueIfPresent(ovKey, queue);
            }
            for (var supKey : d.overriddenKeys()) {
                enqueueIfPresent(supKey, queue);
            }

            // Follow all outgoing references from this declaration
            for (var r : refsBySourceDecl.getOrDefault(cur, List.of())) {
                enqueueIfPresent(r.targetKey(), queue);
                enqueueIfPresent(r.targetOwnerFqName(), queue);
                var isTypeQuery = r.kind() == RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY;
                if ((isTypeQuery || r.kind() == RefKind.REFLECTIVE_ANNOTATION_QUERY)
                        && isProjectAnnotation(r.targetKey())
                        && (isTypeQuery ? queriedTypeAnnos : queriedMemberAnnos).add(r.targetKey())) {
                    if (declsByAnnotation == null) declsByAnnotation = buildDeclsByAnnotation();
                    activateReflectiveDecls(r.targetKey(), isTypeQuery, declsByAnnotation, queue);
                }
            }

            // Follow reflective member & expression references declared in annotation attributes
            if (!d.annotations().isEmpty()) {
                AnnotationRefResolver.enqueueMemberRefs(this, d, queue);
                beanTargetsByName = AnnotationRefResolver.enqueueExprRefs(this, d, beanTargetsByName, queue);
            }
        }
    }

    private boolean isProjectAnnotation(String key) {
        var entry = key != null ? declsByKey.get(key) : null;
        return entry != null && entry.decl().kind() == DeclKind.ANNOTATION;
    }

    private Map<String, List<DeclEntry>> buildDeclsByAnnotation() {
        var byAnn = new HashMap<String, List<DeclEntry>>();
        var mode = models.metaAnnotationMode();
        for (var entry : declsByKey.values()) {
            var annos = entry.decl().annotations();
            if (annos.isEmpty()) continue;
            var seen = new HashSet<String>();
            for (var a : annos) {
                if (a.fqName() != null && !a.fqName().isEmpty() && seen.add(a.fqName())) {
                    byAnn.computeIfAbsent(a.fqName(), k -> new ArrayList<>()).add(entry);
                }
                var metas = switch (mode) {
                    case OFF -> List.<String>of();
                    case ALL -> a.metaAnnotationFqNames();
                    case PROJECT -> projectMetaClosure(a.fqName());
                };
                for (var meta : metas) {
                    if (!meta.isEmpty() && seen.add(meta)) {
                        byAnn.computeIfAbsent(meta, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
        }
        return byAnn;
    }

    private void activateReflectiveDecls(
            String annFq, boolean forTypes, Map<String, List<DeclEntry>> byAnn, Deque<String> queue) {
        for (var entry : byAnn.getOrDefault(annFq, List.of())) {
            var d = entry.decl();
            if (forTypes) {
                if (!isTypeDecl(d.kind())) continue;
                rootKeys.add(d.key());
                enqueueIfPresent(d.key(), queue);
                for (var m : declsByOwner.getOrDefault(d.key(), List.of())) {
                    if (m.decl().kind() == DeclKind.CONSTRUCTOR) {
                        rootKeys.add(m.decl().key());
                        enqueueIfPresent(m.decl().key(), queue);
                    }
                }
            } else if (!isTypeDecl(d.kind()) && d.ownerKey() != null && liveKeys.contains(d.ownerKey())) {
                rootKeys.add(d.key());
                enqueueIfPresent(d.key(), queue);
            }
        }
    }

    void enqueueMatchingMembers(String ownerKey, String memberName, Deque<String> queue) {
        if (ownerKey == null || memberName.isEmpty()) {
            return;
        }
        for (var cur : supertypeClosure(ownerKey)) {
            for (var member : declsByOwner.getOrDefault(cur, List.of())) {
                var md = member.decl();
                if ((md.kind() == DeclKind.METHOD || md.kind() == DeclKind.FIELD)
                        && md.name().equals(memberName)
                        && declsByKey.containsKey(md.key())) {
                    rootKeys.add(md.key());
                    enqueueIfPresent(md.key(), queue);
                }
            }
        }
    }

    private void enqueueIfPresent(String key, Deque<String> queue) {
        if (key != null && declsByKey.containsKey(key) && liveKeys.add(key)) {
            queue.add(key);
        }
    }

    private Set<String> collectAllGraphqlFields() {
        var schema = facts.externalRefs().graphqlTypeFields();
        if (schema.isEmpty()) {
            return Set.of();
        }
        var all = new HashSet<String>();
        for (var fields : schema.values()) {
            all.addAll(fields);
        }
        return all;
    }

    private void enqueueLiveTypeMembers(
            String typeKey,
            DeclEntry entry,
            Set<String> allGraphqlFields,
            Set<String> queriedMemberAnnos,
            Deque<String> queue
    ) {
        var d = entry.decl();
        for (var sup : d.supertypes()) {
            enqueueIfPresent(sup, queue);
        }
        var members = declsByOwner.getOrDefault(typeKey, List.of());
        var hasFrameworkAnnotatedField = false;
        var hasNativeMethod = false;
        for (var member : members) {
            var md = member.decl();
            if (md.isNative()) {
                hasNativeMethod = true;
            }
            if (!hasFrameworkAnnotatedField && md.kind() == DeclKind.FIELD && hasFrameworkBindingAnnotation(md)) {
                hasFrameworkAnnotatedField = true;
            }
        }
        var isConfigHolder = isConfigClass(d) || isNestedInConfigClass(d);
        var hasReflectiveSerializer = hasReflectiveSerializer(entry.unit());
        var isReflectiveProjection = isReflectiveInterfaceProjection(typeKey, entry);
        var directGraphqlFields = facts.externalRefs().graphqlTypeFields().getOrDefault(d.name(), Set.of());
        for (var member : members) {
            var md = member.decl();
            var reflectivelyActivated = !isTypeDecl(md.kind())
                    && !queriedMemberAnnos.isEmpty()
                    && hasMatchingAnnotation(md, queriedMemberAnnos);
            if (reflectivelyActivated) {
                rootKeys.add(md.key());
            }
            if ((reflectivelyActivated
                    || shouldKeepTypeMemberLive(
                            d, md, isConfigHolder, hasFrameworkAnnotatedField,
                            hasReflectiveSerializer, hasNativeMethod, isReflectiveProjection)
                    || hasFrameworkBindingAnnotation(md)
                    || (!allGraphqlFields.isEmpty() && matchesGraphqlField(md, allGraphqlFields, directGraphqlFields)))
                    && liveKeys.add(md.key())) {
                queue.add(md.key());
            }
        }
    }

    private static boolean matchesGraphqlField(
            DeclFact member,
            Set<String> allGraphqlFields,
            Set<String> directGraphqlFields
    ) {
        if (member.isStatic()) {
            return false;
        }
        var name = member.name();
        if (member.kind() == DeclKind.FIELD) {
            return directGraphqlFields.contains(name)
                    || (member.visibility() == Visibility.PUBLIC && allGraphqlFields.contains(name));
        }
        if (member.kind() != DeclKind.METHOD || member.visibility() != Visibility.PUBLIC) {
            return false;
        }
        // graphql-java's PropertyDataFetcher resolves fields by property name on whatever Java type
        // the parent resolver returned, even when the GraphQL type name differs from the Java class name.
        if (member.params().isEmpty() && member.returnType() != null && !"void".equals(member.returnType().fqName())) {
            return allGraphqlFields.contains(name)
                    || matchesPrefixedProperty(name, "get", allGraphqlFields)
                    || matchesPrefixedProperty(name, "is", allGraphqlFields);
        }
        return member.params().size() == 1 && matchesPrefixedProperty(name, "set", allGraphqlFields);
    }

    private static boolean matchesPrefixedProperty(String methodName, String prefix, Set<String> fieldNames) {
        var pLen = prefix.length();
        if (methodName.length() <= pLen || !methodName.startsWith(prefix)) {
            return false;
        }
        var first = methodName.charAt(pLen);
        if (!Character.isUpperCase(first)) {
            return false;
        }
        var prop = Character.toLowerCase(first) + methodName.substring(pLen + 1);
        return fieldNames.contains(prop) || fieldNames.contains(methodName.substring(pLen));
    }

    private boolean isReflectiveInterfaceProjection(String typeKey, DeclEntry entry) {
        if (entry.decl().kind() != DeclKind.INTERFACE) {
            return false;
        }
        var visited = new HashSet<String>();
        var stack = new ArrayDeque<String>();
        visited.add(typeKey);
        stack.push(typeKey);
        var anyReflective = false;
        while (!stack.isEmpty()) {
            var cur = stack.pop();
            var curEntry = declsByKey.get(cur);
            if (!anyReflective && curEntry != null && isInOrReferencedByReflectiveUnit(cur, curEntry)) {
                anyReflective = true;
            }
            for (var subFq : implementorsBySuperFq.getOrDefault(cur, Set.of())) {
                var sub = declsByKey.get(subFq);
                if (sub == null || sub.decl().kind() != DeclKind.INTERFACE) {
                    return false;
                }
                if (visited.add(subFq)) {
                    stack.push(subFq);
                }
            }
        }
        return anyReflective;
    }

    private boolean isInOrReferencedByReflectiveUnit(String typeKey, DeclEntry entry) {
        if (hasReflectiveSerializer(entry.unit())) {
            return true;
        }
        for (var r : refsByTarget.getOrDefault(typeKey, List.of())) {
            if (r.fromDeclKey() != null) {
                var caller = declsByKey.get(r.fromDeclKey());
                if (caller != null && hasReflectiveSerializer(caller.unit())) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean hasFrameworkBindingAnnotation(DeclFact member) {
        var roots = models.roots();
        return hasMatchingAnnotation(member, roots.bindingAnnotations())
                || hasMatchingAnnotation(member, roots.entryAnnotations());
    }

    private static boolean shouldKeepTypeMemberLive(
            DeclFact owner,
            DeclFact member,
            boolean isConfigHolder,
            boolean hasFrameworkAnnotatedField,
            boolean hasReflectiveSerializer,
            boolean hasNativeMethod,
            boolean isReflectiveProjection
    ) {
        return member.isOverride()
                || member.kind() == DeclKind.RECORD_COMPONENT
                || member.kind() == DeclKind.ENUM_CONSTANT
                || (owner.kind() == DeclKind.ANNOTATION && member.kind() == DeclKind.METHOD)
                || (isConfigHolder
                        && ((member.visibility() == Visibility.PUBLIC
                                && member.kind() == DeclKind.METHOD
                                && member.name().startsWith("set")
                                && member.params().size() == 1)
                        || (member.kind() == DeclKind.CONSTRUCTOR
                                && (member.visibility() == Visibility.PUBLIC
                                        || member.visibility() == Visibility.PACKAGE))))
                || (hasFrameworkAnnotatedField && member.kind() == DeclKind.CONSTRUCTOR && member.params().isEmpty())
                || isStandardObjectOrSerializationMethod(member)
                || (hasReflectiveSerializer
                        && ((member.kind() == DeclKind.FIELD && !member.isStatic())
                                || member.kind() == DeclKind.CONSTRUCTOR))
                || (isReflectiveProjection && isProjectionAccessorMethod(member))
                || (hasNativeMethod && member.kind() == DeclKind.FIELD);
    }

    private static boolean isProjectionAccessorMethod(DeclFact member) {
        return member.kind() == DeclKind.METHOD
                && member.isAbstract()
                && !member.isStatic()
                && member.params().isEmpty()
                && member.returnType() != null
                && !"void".equals(member.returnType().fqName());
    }

    public boolean isLive(String declKey) {
        return liveKeys.contains(declKey);
    }

    public boolean isExternalApi(DeclEntry entry) {
        String key = entry.decl().key();
        Boolean cached = externalApiCache.get(key);
        if (cached != null) {
            return cached;
        }
        boolean result = UnwiredRoots.isPublishedApi(this, entry);
        externalApiCache.put(key, result);
        return result;
    }

    public static boolean isProductionFile(FileEntry fe) {
        return !fe.unit().isTest() && !fe.file().isTestFile() && !fe.file().isGenerated();
    }

    public boolean isProductionFile(String path) {
        var fe = filesByPath.get(path);
        return fe == null || isProductionFile(fe);
    }

    public Set<String> supertypeClosure(String startKey) {
        Set<String> cached = supertypeClosureCache.get(startKey);
        if (cached != null) {
            return cached;
        }
        var visited = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        visited.add(startKey);
        queue.add(startKey);
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var typeEntry = declsByKey.get(cur);
            if (typeEntry == null) continue;
            for (var sup : typeEntry.decl().supertypes()) {
                if (visited.add(sup)) {
                    queue.add(sup);
                }
            }
        }
        Set<String> result = Collections.unmodifiableSet(visited);
        supertypeClosureCache.put(startKey, result);
        return result;
    }

    public static boolean isTypeDecl(DeclKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            default -> false;
        };
    }

    private boolean isNestedInConfigClass(DeclFact d) {
        String ownerKey = d.ownerKey();
        while (ownerKey != null) {
            DeclEntry owner = declsByKey.get(ownerKey);
            if (owner == null) return false;
            if (isConfigClass(owner.decl())) return true;
            ownerKey = owner.decl().ownerKey();
        }
        return false;
    }

    public static boolean isStandardObjectOrSerializationMethod(DeclFact d) {
        if (d.kind() != DeclKind.METHOD) return false;
        var params = d.params();
        return switch (d.name()) {
            case "equals" -> params.size() == 1 && hasParamType(params.get(0), "java.lang.Object");
            case "hashCode", "toString", "clone", "close", "readResolve", "writeReplace" -> params.isEmpty();
            case "compareTo" -> params.size() == 1;
            case "readObject" -> params.size() == 1 && hasParamType(params.get(0), "java.io.ObjectInputStream");
            case "writeObject" -> params.size() == 1 && hasParamType(params.get(0), "java.io.ObjectOutputStream");
            default -> false;
        };
    }

    private static boolean hasParamType(ParamFact param, String expectedFqName) {
        return param.type() != null && expectedFqName.equals(param.type().fqName());
    }

    public static int visibilityRank(Visibility v) {
        return switch (v) {
            case PRIVATE -> 0;
            case PACKAGE -> 1;
            case PROTECTED -> 2;
            case PUBLIC -> 3;
        };
    }

    public static String simpleName(String fq) {
        var dot = fq.lastIndexOf('.');
        return dot >= 0 ? fq.substring(dot + 1) : fq;
    }
}
