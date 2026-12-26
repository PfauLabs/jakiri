package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.deslop.jvm.model.LibraryModels;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.CallFact;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.FileFact;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Deterministic, sorted whole-program index built from [ProgramFacts].
/// Order-sensitive collections use sorted [LinkedHashMap]/[TreeSet] for byte-identical
/// ordering while pure lookup tables use encapsulated [HashMap]/[HashSet] for O(1) access.
public final class Program {
    public record DeclEntry(UnitFacts unit, DeclFact decl) {}

    public record FileEntry(UnitFacts unit, FileFact file) {}

    public enum BoilerplateTier {
        NONE,
        RECORD,
        UTILITY,
        VALUE,
        DATA
    }

    private static final Pattern TEST_SUPPORT_NAME = Pattern.compile(
            "(?:^|[-_.:/])(?:tests?|testing|test-?(?:kit|support|utils?|fixtures|common|harness|helpers)|benchmarks?|jmh)$");
    private static final Pattern PADDING_FIELD_NAME = Pattern.compile("(?:p|pad|padding|b|l)[0-9]+|pad|padding");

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
    public final Set<String> allProdPackages;
    public final Set<String> configClassFqNames;
    public final Set<String> rootKeys;

    private final AnnotationMatcher annotations;
    private final Map<String, List<RefFact>> constructionsByTypeFq;
    private final Set<String> mockedTypeFqNames;
    private final Map<String, List<RefFact>> refsBySourceDecl;
    private final Set<String> nativeMethodOwnerKeys;
    private final Map<String, Set<String>> inheritedOverridesByMethod;
    private final Set<String> directConfigClassFqNames;
    private final Set<String> liveKeys;
    private final Set<String> productionLiveKeys;
    private final Set<String> testSupportProjects;
    // Rules on two threads fill these.
    private final Map<String, Boolean> externalApiCache = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> supertypeClosureCache = new ConcurrentHashMap<>();
    private final Map<String, String> topLevelOwnerCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> reflectiveUnitCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> diUnitCache = new ConcurrentHashMap<>();
    private final Map<String, BoilerplateTier> boilerplateTierCache = new ConcurrentHashMap<>();
    private final Thread flowThread = Thread.currentThread();
    private @Nullable CodeFlow flow;

    private Program(
            ProgramFacts facts,
            LibraryModels models,
            Map<String, FileEntry> filesByPath,
            Map<String, DeclEntry> declsByKey,
            List<DeclEntry> prodDecls,
            IndexAccumulator acc) {
        this.facts = facts;
        this.models = models;
        this.filesByPath = filesByPath;
        this.declsByKey = declsByKey;
        this.prodDecls = prodDecls;
        this.declsByOwner = acc.declsByOwner;
        this.refsByTarget = acc.refsByTarget;
        this.callsByTarget = acc.callsByTarget;
        this.implementorsBySuperFq = acc.implementorsBySuperFq;
        this.overridesBySuperKey = acc.overridesBySuperKey;
        this.inheritedOverridesByMethod = acc.inheritedOverridesByMethod;
        this.classStructuresByKey = acc.classStructuresByKey;
        this.allProdPackages = Collections.unmodifiableSet(acc.prodPackages);
        this.testSupportProjects = findTestSupportProjects(facts);
        this.annotations = new AnnotationMatcher(models, declsByKey);
        this.constructionsByTypeFq = acc.constructionsByTypeFq;
        this.mockedTypeFqNames = acc.mockedTypeFqNames;
        this.refsBySourceDecl = acc.refsBySourceDecl;
        this.nativeMethodOwnerKeys = acc.nativeMethodOwnerKeys;

        var directConfigs = new HashSet<String>();
        var prodConfigs = new TreeSet<String>();
        populateModelDerivedIndices(directConfigs, prodConfigs);
        this.directConfigClassFqNames = directConfigs;
        this.configClassFqNames = Collections.unmodifiableSet(prodConfigs);

        var initialRoots = UnwiredRoots.computeRoots(this);
        var liveness = LivenessAnalyzer.compute(this, initialRoots, acc.refsBySourceDecl);
        this.rootKeys = liveness.rootKeys();
        this.liveKeys = liveness.liveKeys();
        this.productionLiveKeys = LivenessAnalyzer.computeProductionLive(this, initialRoots, acc.refsBySourceDecl);
    }

    public static Program build(ProgramFacts facts, LibraryModels models) {
        var resolvedModels = Objects.requireNonNull(models, "models");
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
            acc.implementorsBySuperFq
                    .computeIfAbsent(e.getKey(), k -> new TreeSet<>())
                    .addAll(e.getValue());
        }

        var filesByPath = sortToLinkedMap(acc.tempFiles);
        var declsByKey = sortToLinkedMap(acc.tempDecls);
        var prod = Collections.unmodifiableList(collectProductionDecls(declsByKey, filesByPath));
        return new Program(facts, resolvedModels, filesByPath, declsByKey, prod, acc);
    }

    private void populateModelDerivedIndices(Set<String> directConfigs, Set<String> prodConfigs) {
        var cfg = models.config();
        var mockAnnos = models.test().mockAnnotations();
        for (var entry : declsByKey.values()) {
            var d = entry.decl();
            if (isTypeDecl(d.kind())) {
                if (isDirectConfigType(d, cfg)) {
                    directConfigs.add(d.fqName());
                    if (!entry.unit().isTest()) {
                        prodConfigs.add(d.fqName());
                    }
                }
            } else if (d.kind() == DeclKind.FIELD
                    && d.fieldType() != null
                    && !d.fieldType().fqName().isEmpty()
                    && hasMatchingAnnotation(d, mockAnnos)) {
                mockedTypeFqNames.add(d.fieldType().fqName());
            }
        }
        if (!directConfigs.isEmpty()) {
            for (var entry : declsByKey.values()) {
                var d = entry.decl();
                if (isTypeDecl(d.kind()) && !entry.unit().isTest() && isNestedInAnyConfig(d, directConfigs)) {
                    prodConfigs.add(d.fqName());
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

    /// The analyses fill caches that are not safe for several threads.
    public CodeFlow flow() {
        if (Thread.currentThread() != flowThread) {
            throw new IllegalStateException("only the thread that built the program may follow its code");
        }
        if (flow == null) {
            flow = new CodeFlow(this);
        }
        return flow;
    }

    public boolean isInstantiated(String fqName) {
        return constructionsByTypeFq.containsKey(fqName);
    }

    /// Every `new X(...)` and `X::new` of the type itself, Lombok-generated code included.
    public List<RefFact> constructionsOf(String fqName) {
        return constructionsByTypeFq.getOrDefault(fqName, List.of());
    }

    /// Everything the declaration itself mentions, library members included.
    public List<RefFact> refsFrom(String declKey) {
        return refsBySourceDecl.getOrDefault(declKey, List.of());
    }

    public boolean isMocked(String fqName) {
        return mockedTypeFqNames.contains(fqName);
    }

    public boolean hasNativeMethod(String typeKey) {
        return nativeMethodOwnerKeys.contains(typeKey);
    }

    public boolean isInheritedOverride(String methodKey) {
        return inheritedOverridesByMethod.containsKey(methodKey);
    }

    Set<String> inheritedOverriddenKeys(String methodKey) {
        return inheritedOverridesByMethod.getOrDefault(methodKey, Set.of());
    }

    public boolean hasMethodRef(String declKey) {
        for (var r : refsByTarget.getOrDefault(declKey, List.of())) {
            if (r.kind() == RefKind.METHOD_REF) {
                return true;
            }
        }
        return false;
    }

    public boolean hasNarrowerVisibility(DeclFact target, Visibility wrapperVis) {
        var wrapperRank = visibilityRank(wrapperVis);
        if (visibilityRank(target.visibility()) < wrapperRank) {
            return true;
        }
        var cur = target.ownerKey();
        while (cur != null) {
            var ownerEntry = declsByKey.get(cur);
            if (ownerEntry == null) {
                break;
            }
            if (visibilityRank(ownerEntry.decl().visibility()) < wrapperRank) {
                return true;
            }
            cur = ownerEntry.decl().ownerKey();
        }
        return false;
    }

    public BoilerplateTier boilerplateTier(String classKey, Supplier<BoilerplateTier> classifier) {
        return boilerplateTierCache.computeIfAbsent(classKey, k -> classifier.get());
    }

    public boolean isConfigClass(DeclFact d) {
        return directConfigClassFqNames.contains(d.fqName());
    }

    boolean isNestedInConfigClass(DeclFact d) {
        return isNestedInAnyConfig(d, directConfigClassFqNames);
    }

    public boolean hasConfigFieldAnnotation(DeclFact field) {
        return hasMatchingAnnotation(field, models.config().fieldAnnotations());
    }

    public boolean hasReflectiveSerializer(UnitFacts unit) {
        return reflectiveUnitCache.computeIfAbsent(
                unit.unitId(), k -> models.hasReflectiveSerializer(unit.externalArtifacts(), unit.classpathJarNames()));
    }

    boolean hasDaggerOrGuice(UnitFacts unit) {
        return diUnitCache.computeIfAbsent(
                unit.unitId(), k -> models.hasDiContainer(unit.externalArtifacts(), unit.classpathJarNames()));
    }

    public boolean hasMatchingAnnotation(DeclFact d, Set<String> targets) {
        return annotations.hasMatchingAnnotation(d, targets);
    }

    public boolean hasMatchingAnnotation(DeclFact d, FqMatcher matcher) {
        return annotations.hasMatchingAnnotation(d, matcher);
    }

    public boolean annotationMatchesAny(AnnotationFact a, Set<String> targets) {
        return annotations.annotationMatchesAny(a, targets);
    }

    public boolean annotationMatchesAny(AnnotationFact a, FqMatcher matcher) {
        return annotations.annotationMatchesAny(a, matcher);
    }

    public boolean hasMatchingParamAnnotation(ParamFact p, Set<String> targets) {
        return annotations.hasMatchingParamAnnotation(p, targets);
    }

    public List<String> customAnnotations(DeclFact d) {
        return annotations.customAnnotations(d);
    }

    Set<String> projectMetaClosure(String startFq) {
        return annotations.projectMetaClosure(startFq);
    }

    public boolean hasFrameworkBindingAnnotation(DeclFact member) {
        var roots = models.roots();
        return hasMatchingAnnotation(member, roots.bindingAnnotations())
                || hasMatchingAnnotation(member, roots.entryAnnotations());
    }

    public boolean isLive(String declKey) {
        return liveKeys.contains(declKey);
    }

    /// The mention is in production code that may run.
    public boolean isLiveProduction(RefFact ref) {
        var file = filesByPath.get(ref.pos().file());
        if (file != null && (file.unit().isTest() || file.file().isTestFile())) {
            return false; // generated production code counts, since it runs like any other
        }
        var from = ref.fromDeclKey();
        if (from == null || isProductionLive(from)) {
            return true;
        }
        // The initializer of a field nobody reads still runs with its class.
        var entry = declsByKey.get(from);
        return entry != null
                && entry.decl().kind() == DeclKind.FIELD
                && entry.decl().ownerKey() != null
                && isProductionLive(entry.decl().ownerKey());
    }

    /// The mention is in a member that Lombok or the compiler wrote.
    public boolean isGeneratedRef(RefFact ref) {
        var from = ref.fromDeclKey() == null ? null : declsByKey.get(ref.fromDeclKey());
        return from != null && from.decl().isSynthetic();
    }

    /// The build contains every caller of the method or constructor, so it may change its signature.
    public boolean ownsSignature(DeclEntry entry) {
        var d = entry.decl();
        return isLive(d.key())
                && !isExternalApi(entry)
                && !rootKeys.contains(d.key())
                && !hasFrameworkBindingAnnotation(d)
                && !facts.externalRefs().bytecodeMethods().contains(d.key())
                && !d.isOverride()
                && overridesBySuperKey.getOrDefault(d.key(), Set.of()).isEmpty()
                && d.params().stream().noneMatch(this::isFilledByFramework)
                && !isGraphqlResolverMethod(d);
    }

    /// `@Observes`, `@RequestParam` and the like: the framework calls the method, whatever the build does.
    private boolean isFilledByFramework(ParamFact param) {
        var roots = models.roots();
        for (var annotation : param.annotationFqNames()) {
            if (roots.entryAnnotations().matches(annotation)
                    || roots.bindingAnnotations().matches(annotation)
                    || annotation.startsWith("org.springframework.web.bind.")
                    || annotation.startsWith("org.springframework.messaging.")
                    || annotation.startsWith("jakarta.ws.rs.")
                    || annotation.startsWith("jakarta.enterprise.event.")
                    || annotation.startsWith("javax.ws.rs.")
                    || annotation.startsWith("javax.enterprise.event.")) {
                return true;
            }
        }
        return hasMatchingParamAnnotation(param, models.reflection().payloadParamAnnotations());
    }

    /// graphql-java-tools calls the public methods of a resolver by the names in the schema.
    public boolean isGraphqlResolverMethod(DeclFact d) {
        return d.kind() == DeclKind.METHOD
                && d.visibility() == Visibility.PUBLIC
                && d.ownerFqName() != null
                && supertypeClosure(d.ownerFqName()).stream()
                        .anyMatch(s -> s.startsWith("graphql.kickstart.tools.")
                                || s.startsWith("com.coxautodev.graphql.tools."));
    }

    /// A project that exists for the tests of others: it is named so, or only test source sets depend on it.
    public boolean isTestSupport(UnitFacts unit) {
        return TEST_SUPPORT_NAME
                        .matcher(unit.projectPath().toLowerCase(Locale.ROOT))
                        .find()
                || testSupportProjects.contains(unit.projectPath());
    }

    private static Set<String> findTestSupportProjects(ProgramFacts facts) {
        var projectByUnit = new HashMap<String, String>();
        facts.units().forEach(u -> projectByUnit.put(u.unitId(), u.projectPath()));
        var usedByTests = new HashSet<String>();
        var usedByProduction = new HashSet<String>();
        for (var unit : facts.units()) {
            for (var dependency : unit.dependencies()) {
                var project = projectByUnit.get(dependency);
                if (project != null && !project.equals(unit.projectPath())) {
                    (unit.isTest() ? usedByTests : usedByProduction).add(project);
                }
            }
        }
        usedByTests.removeAll(usedByProduction);
        return usedByTests;
    }

    /// Reachable from an entry point or public API without the help of tests.
    public boolean isProductionLive(String declKey) {
        return productionLiveKeys.contains(declKey);
    }

    public boolean isExternalApi(DeclEntry entry) {
        var key = entry.decl().key();
        var cached = externalApiCache.get(key);
        if (cached != null) {
            return cached;
        }
        var result = UnwiredRoots.isPublishedApi(this, entry);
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
        var cached = supertypeClosureCache.get(startKey);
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
            visited.addAll(typeEntry.decl().indirectSupertypes());
        }
        var result = Collections.unmodifiableSet(visited);
        supertypeClosureCache.put(startKey, result);
        return result;
    }

    public String topLevelOwner(String declKey) {
        var cached = topLevelOwnerCache.get(declKey);
        if (cached != null) {
            return cached;
        }
        var cur = declKey;
        while (true) {
            var de = declsByKey.get(cur);
            if (de == null || de.decl().ownerKey() == null) {
                topLevelOwnerCache.put(declKey, cur);
                return cur;
            }
            var next = de.decl().ownerKey();
            var nextCached = topLevelOwnerCache.get(next);
            if (nextCached != null) {
                topLevelOwnerCache.put(declKey, nextCached);
                return nextCached;
            }
            cur = next;
        }
    }

    public static boolean isTypeDecl(DeclKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            default -> false;
        };
    }

    public boolean declaresType(String fqName) {
        var entry = declsByKey.get(fqName);
        return entry != null && isTypeDecl(entry.decl().kind());
    }

    public static boolean isStandardObjectMethod(DeclFact d) {
        if (d.kind() != DeclKind.METHOD) return false;
        var params = d.params();
        return switch (d.name()) {
            case "equals" -> params.size() == 1 && hasParamType(params.getFirst(), "java.lang.Object");
            case "hashCode", "toString", "clone", "close" -> params.isEmpty();
            case "compareTo" -> params.size() == 1;
            default -> false;
        };
    }

    private static boolean isSerializationMethod(DeclFact d) {
        if (d.kind() != DeclKind.METHOD) return false;
        var params = d.params();
        return switch (d.name()) {
            case "readResolve", "writeReplace" -> params.isEmpty();
            case "readObject" -> params.size() == 1 && hasParamType(params.getFirst(), "java.io.ObjectInputStream");
            case "writeObject" -> params.size() == 1 && hasParamType(params.getFirst(), "java.io.ObjectOutputStream");
            default -> false;
        };
    }

    public static boolean isStandardObjectOrSerializationMethod(DeclFact d) {
        return isStandardObjectMethod(d) || isSerializationMethod(d);
    }

    public static boolean isPrimitivePaddingField(DeclFact d) {
        return d.kind() == DeclKind.FIELD
                && d.fieldType() != null
                && d.fieldType().isPrimitive()
                && PADDING_FIELD_NAME.matcher(d.name()).matches();
    }

    public boolean hasTypeOrSupertypeAnnotation(DeclFact typeDecl, FqMatcher matcher) {
        if (matcher.isEmpty()) {
            return false;
        }
        if (hasMatchingAnnotation(typeDecl, matcher)) {
            return true;
        }
        for (var sup : supertypeClosure(typeDecl.fqName())) {
            if (!sup.equals(typeDecl.fqName())) {
                var supEntry = declsByKey.get(sup);
                if (supEntry != null && hasMatchingAnnotation(supEntry.decl(), matcher)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isPublicBeanAccessor(DeclFact d) {
        return isPublicBeanGetter(d) || isPublicBeanSetter(d);
    }

    public static boolean isPublicBeanGetter(DeclFact d) {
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

    static boolean hasBeanPrefix(String name, String prefix) {
        return name.length() > prefix.length()
                && name.startsWith(prefix)
                && Character.isUpperCase(name.charAt(prefix.length()));
    }

    private static boolean hasParamType(ParamFact param, String expectedFqName) {
        return expectedFqName.equals(param.type().fqName());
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

    private boolean isNestedInAnyConfig(DeclFact d, Set<String> directConfigs) {
        var ownerKey = d.ownerKey();
        while (ownerKey != null) {
            var owner = declsByKey.get(ownerKey);
            if (owner == null) return false;
            if (directConfigs.contains(owner.decl().fqName())) return true;
            ownerKey = owner.decl().ownerKey();
        }
        return false;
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
        final Map<String, Set<String>> inheritedOverridesByMethod = new HashMap<>();
        final Map<String, ClassStructureFact> classStructuresByKey = new HashMap<>();
        final Map<String, List<RefFact>> constructionsByTypeFq = new HashMap<>();
        final Set<String> mockedTypeFqNames = new HashSet<>();
        final Set<String> nativeMethodOwnerKeys = new HashSet<>();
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
                callsByTarget
                        .computeIfAbsent(c.targetKey(), k -> new ArrayList<>())
                        .add(c);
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
                declsByOwner
                        .computeIfAbsent(d.ownerKey(), k -> new ArrayList<>())
                        .add(entry);
                if (d.kind() == DeclKind.METHOD && d.isNative()) {
                    nativeMethodOwnerKeys.add(d.ownerKey());
                }
            }
            if (isTypeDecl(d.kind())) {
                for (var sup : d.supertypes()) {
                    implementorsBySuperFq
                            .computeIfAbsent(sup, k -> new TreeSet<>())
                            .add(d.fqName());
                }
            }
            for (var ov : d.overriddenKeys()) {
                overridesBySuperKey.computeIfAbsent(ov, k -> new TreeSet<>()).add(d.key());
            }
        }

        private void indexRef(RefFact r) {
            if (r.kind() == RefKind.INHERITED_OVERRIDE) {
                if (r.fromDeclKey() != null) {
                    overridesBySuperKey
                            .computeIfAbsent(r.targetKey(), k -> new TreeSet<>())
                            .add(r.fromDeclKey());
                    inheritedOverridesByMethod
                            .computeIfAbsent(r.fromDeclKey(), k -> new TreeSet<>())
                            .add(r.targetKey());
                }
                return;
            }
            refsByTarget.computeIfAbsent(r.targetKey(), k -> new ArrayList<>()).add(r);
            if (r.kind() == RefKind.ANONYMOUS_IMPL) {
                var anonKey = "<anonymous>@" + r.pos().location();
                implementorsBySuperFq
                        .computeIfAbsent(r.targetKey(), k -> new TreeSet<>())
                        .add(anonKey);
            }
            if (r.kind() == RefKind.OVERRIDE) {
                var anonKey = "<anonymous>@" + r.pos().location();
                overridesBySuperKey
                        .computeIfAbsent(r.targetKey(), k -> new TreeSet<>())
                        .add(anonKey);
            }
            if ((r.kind() == RefKind.NEW
                            || (r.kind() == RefKind.METHOD_REF && r.targetKey().contains("#<init>(")))
                    && !r.targetOwnerFqName().isEmpty()) {
                constructionsByTypeFq
                        .computeIfAbsent(r.targetOwnerFqName(), k -> new ArrayList<>())
                        .add(r);
            }
            if (r.fromDeclKey() != null) {
                refsBySourceDecl
                        .computeIfAbsent(r.fromDeclKey(), k -> new ArrayList<>())
                        .add(r);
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
            Map<String, DeclEntry> declsByKey, Map<String, FileEntry> filesByPath) {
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
}
