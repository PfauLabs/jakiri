package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.deslop.jvm.bytecode.BytecodeRefScanner;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.deslop.jvm.scan.ExternalResourceScanner;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BuildGraph;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.SubgraphRequest;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.JavacOptions.SourceEntry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import lombok.Getter;
import lombok.experimental.Accessors;
import lombok.experimental.UtilityClass;

/**
 * Runs javac across every unit of a {@link BuildModel} in topological order using an in-memory
 * file manager, extracting deterministic {@link ProgramFacts} without writing into the analyzed
 * project.
 */
@UtilityClass
public final class JavacExtractor {

    public static ProgramFacts extract(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles,
            SemanticModels semanticModels
    ) {
        return extractWithCache(model, fileOverrides, deletedFiles, UnitCache.defaultInstance(), semanticModels);
    }

    static ProgramFacts extractWithCache(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles,
            UnitCache cache,
            SemanticModels semanticModels
    ) {
        var compiler = requireCompiler();
        var normOverrides = normalizeOverrides(fileOverrides);
        var normDeleted = normalizeDeleted(deletedFiles);
        var graph = BuildGraph.of(model.units());
        var runCaches = new RunCaches();
        var activeCache = normOverrides.isEmpty() && normDeleted.isEmpty() && cache != null && cache.isEnabled()
                ? cache
                : null;
        var models = semanticModels != null ? semanticModels : SemanticModels.EMPTY;
        var modelsFp = models.fingerprint();

        var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                compiler,
                model.rootDir(),
                graph.ordered(),
                graph.byId(),
                graph.directDeps(),
                graph.reverseDeps(),
                graph.transDeps(),
                graph.hasCycle(),
                Map.of(),
                null,
                normOverrides,
                normDeleted,
                true,
                false,
                false,
                activeCache,
                runCaches,
                isFullApMode(),
                models,
                modelsFp
        ));
        return assembleProgramFacts(model, graph.ordered(), batch.unitFacts(), batch.stringLiterals(), batch.notes());
    }

    /**
     * Opens a reusable incremental extraction session over {@code model}. The initial whole-program
     * extraction retains baseline per-unit sources, facts, and non-leaf bytecode indices so
     * subsequent {@link Session#diagnose} and {@link Session#reextract} calls only recompile the
     * affected unit subgraph.
     */
    public static Session openSession(BuildModel model, SemanticModels semanticModels) {
        return openSessionWithCache(model, UnitCache.defaultInstance(), semanticModels);
    }

    static Session openSessionWithCache(BuildModel model, UnitCache cache, SemanticModels semanticModels) {
        var compiler = requireCompiler();
        var graph = BuildGraph.of(model.units());
        var runCaches = new RunCaches();
        var activeCache = cache != null && cache.isEnabled() ? cache : null;
        var fullAp = isFullApMode();
        var models = semanticModels != null ? semanticModels : SemanticModels.EMPTY;
        var modelsFp = models.fingerprint();

        var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                compiler,
                model.rootDir(),
                graph.ordered(),
                graph.byId(),
                graph.directDeps(),
                graph.reverseDeps(),
                graph.transDeps(),
                graph.hasCycle(),
                Map.of(),
                null,
                Map.of(),
                Set.of(),
                true,
                true,
                true,
                activeCache,
                runCaches,
                fullAp,
                models,
                modelsFp
        ));
        var initial = assembleProgramFacts(
                model, graph.ordered(), batch.unitFacts(), batch.stringLiterals(), batch.notes()
        );
        return new Session(
                model,
                compiler,
                initial,
                graph,
                batch.sources(),
                batch.indices(),
                batch.unitFacts(),
                batch.stringLiterals(),
                batch.notes(),
                runCaches,
                fullAp,
                models,
                modelsFp
        );
    }

    /**
     * Immutable baseline compilation session supporting fast affected-subgraph diagnostics and
     * incremental fact re-extraction over in-memory overlays.
     */
    public static final class Session {
        private final BuildModel model;
        private final JavaCompiler compiler;
        @Getter
        @Accessors(fluent = true)
        private final ProgramFacts initialFacts;
        private final BuildGraph graph;
        private final Map<String, List<SourceEntry>> baseSources;
        private final Map<String, UnitIndex> baseIndices;
        private final Map<String, UnitIndex> checkpointIndices;
        private Map<Path, String> checkpointOverrides = Map.of();
        private Set<Path> checkpointDeleted = Set.of();
        @Getter
        @Accessors(fluent = true)
        private int diagnoseCompileCount;
        private final Map<String, UnitFacts> baseUnitFacts;
        private final Map<String, Set<String>> baseStringLiterals;
        private final Map<String, List<String>> baseNotes;
        private final Map<Path, Set<String>> pathToUnitIds;
        private final Map<String, List<Path>> normalizedSourceDirs;
        private final RunCaches runCaches;
        private final boolean fullApMode;
        private final SemanticModels semanticModels;
        private final String semanticModelsFingerprint;

        private Session(
                BuildModel model,
                JavaCompiler compiler,
                ProgramFacts initialFacts,
                BuildGraph graph,
                Map<String, List<SourceEntry>> baseSources,
                Map<String, UnitIndex> baseIndices,
                Map<String, UnitFacts> baseUnitFacts,
                Map<String, Set<String>> baseStringLiterals,
                Map<String, List<String>> baseNotes,
                RunCaches runCaches,
                boolean fullApMode,
                SemanticModels semanticModels,
                String semanticModelsFingerprint
        ) {
            this.model = model;
            this.compiler = compiler;
            this.initialFacts = initialFacts;
            this.graph = graph;
            this.baseSources = baseSources;
            this.baseIndices = baseIndices;
            this.checkpointIndices = new TreeMap<>(baseIndices);
            this.baseUnitFacts = baseUnitFacts;
            this.baseStringLiterals = baseStringLiterals;
            this.baseNotes = baseNotes;
            this.runCaches = runCaches;
            this.fullApMode = fullApMode;
            this.semanticModels = semanticModels;
            this.semanticModelsFingerprint = semanticModelsFingerprint;

            var pMap = new TreeMap<Path, Set<String>>();
            for (var e : baseSources.entrySet()) {
                for (var se : e.getValue()) {
                    pMap.computeIfAbsent(se.path(), k -> new TreeSet<>()).add(e.getKey());
                }
            }
            this.pathToUnitIds = pMap;

            var dirMap = new TreeMap<String, List<Path>>();
            for (var u : graph.ordered()) {
                var dirs = new ArrayList<Path>(u.javaDirs().size() + u.generatedDirs().size());
                for (var d : u.javaDirs()) {
                    dirs.add(d.toAbsolutePath().normalize());
                }
                for (var d : u.generatedDirs()) {
                    dirs.add(d.toAbsolutePath().normalize());
                }
                dirMap.put(u.unitId(), List.copyOf(dirs));
            }
            this.normalizedSourceDirs = dirMap;
        }

        List<String> diagnose(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            return diagnoseInternal(fileOverrides, deletedFiles, false);
        }

        /**
         * Verifies the candidate overlay against the current committed checkpoint; when compilation
         * succeeds, advances the checkpoint's in-memory bytecode indices so subsequent calls only
         * recompile units changed relative to this checkpoint.
         */
        public List<String> diagnoseAndCommit(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            return diagnoseInternal(fileOverrides, deletedFiles, true);
        }

        private List<String> diagnoseInternal(
                Map<Path, String> fileOverrides,
                Set<Path> deletedFiles,
                boolean commitOnSuccess
        ) {
            var normOverrides = normalizeOverrides(fileOverrides);
            var normDeleted = normalizeDeleted(deletedFiles);
            var changedPaths = diffOverlayPaths(normOverrides, normDeleted, checkpointOverrides, checkpointDeleted);
            if (changedPaths.isEmpty()) {
                return List.of();
            }
            var directlyAffected = findDirectlyAffectedUnits(changedPaths);
            if (directlyAffected.isEmpty()) {
                if (commitOnSuccess) {
                    checkpointOverrides = normOverrides;
                    checkpointDeleted = normDeleted;
                }
                return List.of();
            }
            var affected = propagateReverseDeps(directlyAffected);
            diagnoseCompileCount++;
            try {
                var batch = JavacBatchRunner.executeSubgraph(
                        affectedRequest(
                                buildAffectedSubgraph(affected),
                                checkpointIndices,
                                normOverrides,
                                normDeleted,
                                false,
                                commitOnSuccess
                        ));
                if (commitOnSuccess) {
                    for (var id : affected) {
                        checkpointIndices.remove(id);
                    }
                    checkpointIndices.putAll(batch.indices());
                    checkpointOverrides = normOverrides;
                    checkpointDeleted = normDeleted;
                }
                return List.of();
            } catch (CompilationException ce) {
                return ce.errors();
            } catch (IllegalStateException ise) {
                if (ise.getCause() instanceof IOException ioe) {
                    return List.of("Cannot create JPMS scratch directory: " + ioe.getMessage());
                }
                throw ise;
            }
        }

        public ProgramFacts reextract(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            var normOverrides = normalizeOverrides(fileOverrides);
            var normDeleted = normalizeDeleted(deletedFiles);
            var affected = computeAffectedUnits(normOverrides, normDeleted);
            if (affected.isEmpty()) {
                return initialFacts;
            }
            var batch = JavacBatchRunner.executeSubgraph(
                    affectedRequest(buildAffectedSubgraph(affected), baseIndices, normOverrides, normDeleted, true, false));

            var mergedFacts = new TreeMap<>(baseUnitFacts);
            var mergedLiterals = new TreeMap<>(baseStringLiterals);
            var mergedNotes = new TreeMap<>(baseNotes);
            for (var id : affected) {
                mergedFacts.remove(id);
                mergedLiterals.remove(id);
                mergedNotes.remove(id);
            }
            mergedFacts.putAll(batch.unitFacts());
            mergedLiterals.putAll(batch.stringLiterals());
            mergedNotes.putAll(batch.notes());

            return assembleProgramFacts(model, graph.ordered(), mergedFacts, mergedLiterals, mergedNotes);
        }

        private SubgraphRequest affectedRequest(
                AffectedSubgraph sub,
                Map<String, UnitIndex> baselineIndices,
                Map<Path, String> normOverrides,
                Set<Path> normDeleted,
                boolean extractFacts,
                boolean retainNonLeafIndices
        ) {
            return new SubgraphRequest(
                    compiler,
                    model.rootDir(),
                    sub.ordered(),
                    graph.byId(),
                    sub.directDeps(),
                    sub.reverseDeps(),
                    graph.transDeps(),
                    graph.hasCycle(),
                    baselineIndices,
                    baseSources,
                    normOverrides,
                    normDeleted,
                    extractFacts,
                    retainNonLeafIndices,
                    false,
                    null,
                    runCaches,
                    fullApMode,
                    semanticModels,
                    semanticModelsFingerprint
            );
        }

        private Set<String> computeAffectedUnits(Map<Path, String> normOverrides, Set<Path> normDeleted) {
            if (normOverrides.isEmpty() && normDeleted.isEmpty()) {
                return Set.of();
            }
            var changedPaths = new TreeSet<Path>();
            changedPaths.addAll(normOverrides.keySet());
            changedPaths.addAll(normDeleted);
            var directlyAffected = findDirectlyAffectedUnits(changedPaths);
            if (directlyAffected.isEmpty()) {
                return Set.of();
            }
            return propagateReverseDeps(directlyAffected);
        }

        private static Set<Path> diffOverlayPaths(
                Map<Path, String> nextOverrides,
                Set<Path> nextDeleted,
                Map<Path, String> prevOverrides,
                Set<Path> prevDeleted
        ) {
            var changed = new TreeSet<Path>();
            for (var e : nextOverrides.entrySet()) {
                if (!e.getValue().equals(prevOverrides.get(e.getKey()))) {
                    changed.add(e.getKey());
                }
            }
            for (var p : prevOverrides.keySet()) {
                if (!nextOverrides.containsKey(p)) {
                    changed.add(p);
                }
            }
            for (var p : nextDeleted) {
                if (!prevDeleted.contains(p)) {
                    changed.add(p);
                }
            }
            for (var p : prevDeleted) {
                if (!nextDeleted.contains(p)) {
                    changed.add(p);
                }
            }
            return changed;
        }

        private Set<String> findDirectlyAffectedUnits(Set<Path> changedPaths) {
            var directlyAffected = new TreeSet<String>();
            for (var p : changedPaths) {
                var known = pathToUnitIds.get(p);
                if (known != null) {
                    directlyAffected.addAll(known);
                }
                for (var e : normalizedSourceDirs.entrySet()) {
                    if (!directlyAffected.contains(e.getKey()) && isUnderAnyDir(p, e.getValue())) {
                        directlyAffected.add(e.getKey());
                    }
                }
            }
            return directlyAffected;
        }

        private static boolean isUnderAnyDir(Path path, List<Path> dirs) {
            for (var dir : dirs) {
                if (path.startsWith(dir)) {
                    return true;
                }
            }
            return false;
        }

        private Set<String> propagateReverseDeps(Set<String> seeds) {
            var closure = new TreeSet<String>();
            var queue = new ArrayDeque<>(seeds);
            while (!queue.isEmpty()) {
                var id = queue.poll();
                if (!closure.add(id)) {
                    continue;
                }
                for (var dependent : graph.reverseDeps().getOrDefault(id, Set.of())) {
                    if (!closure.contains(dependent)) {
                        queue.add(dependent);
                    }
                }
            }
            return closure;
        }

        private AffectedSubgraph buildAffectedSubgraph(Set<String> affected) {
            var affectedOrdered = new ArrayList<UnitModel>(affected.size());
            var subDirect = new TreeMap<String, Set<String>>();
            var subReverse = new TreeMap<String, Set<String>>();
            for (var u : graph.ordered()) {
                String id = u.unitId();
                if (!affected.contains(id)) {
                    continue;
                }
                affectedOrdered.add(u);
                var dSet = new TreeSet<String>();
                for (String dep : graph.directDeps().getOrDefault(id, Set.of())) {
                    if (affected.contains(dep)) {
                        dSet.add(dep);
                    }
                }
                subDirect.put(id, dSet);

                var rSet = new TreeSet<String>();
                for (String depOf : graph.reverseDeps().getOrDefault(id, Set.of())) {
                    if (affected.contains(depOf)) {
                        rSet.add(depOf);
                    }
                }
                subReverse.put(id, rSet);
            }
            return new AffectedSubgraph(affectedOrdered, subDirect, subReverse);
        }
    }

    private record AffectedSubgraph(
            List<UnitModel> ordered,
            Map<String, Set<String>> directDeps,
            Map<String, Set<String>> reverseDeps
    ) {}

    private static JavaCompiler requireCompiler() {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                    "No system Java compiler available; jakiri requires a JDK 21+ (not a JRE)"
            );
        }
        return compiler;
    }

    private static ProgramFacts assembleProgramFacts(
            BuildModel model,
            List<UnitModel> ordered,
            Map<String, UnitFacts> factsByUnit,
            Map<String, Set<String>> literalsByUnit,
            Map<String, List<String>> notesByUnit
    ) {
        var unitFacts = new ArrayList<UnitFacts>(ordered.size());
        var allStringLiteralFqNames = new TreeSet<String>();
        var allNotes = new ArrayList<String>();
        for (var u : ordered) {
            String id = u.unitId();
            UnitFacts uf = factsByUnit.get(id);
            if (uf != null) {
                unitFacts.add(uf);
            }
            Set<String> lits = literalsByUnit.get(id);
            if (lits != null) {
                allStringLiteralFqNames.addAll(lits);
            }
            List<String> unitNotes = notesByUnit.get(id);
            if (unitNotes != null) {
                allNotes.addAll(unitNotes);
            }
        }
        var externalRefs = scanExternalRefs(model, allStringLiteralFqNames);
        unitFacts.sort(Comparator.comparing(UnitFacts::unitId));
        return new ProgramFacts(
                unitFacts,
                model.usedByExcluded(),
                model.mainClasses(),
                model.manifestClasses(),
                externalRefs,
                allNotes
        );
    }

    private static ExternalRefs scanExternalRefs(BuildModel model, Set<String> stringLiteralFqNames) {
        var resourceDirs = new ArrayList<Path>();
        var otherSourceDirs = new ArrayList<Path>();
        var otherClassesDirs = new ArrayList<Path>();
        for (var unit : model.units()) {
            resourceDirs.addAll(unit.resourceDirs());
            otherSourceDirs.addAll(unit.otherSourceDirs());
            otherClassesDirs.addAll(unit.otherClassesDirs());
        }
        var scanned = ExternalResourceScanner.scan(
                resourceDirs, otherSourceDirs, ExternalResourceScanner.JAVA_SIBLING_EXTENSIONS
        );
        var resourceFqNames = new TreeSet<>(scanned.resourceFqNames());
        for (var manifestClass : model.manifestClasses()) {
            if (manifestClass.indexOf('$') >= 0) {
                resourceFqNames.add(manifestClass.replace('$', '.'));
            }
        }
        var normalizedLiterals = new TreeSet<String>();
        for (var lit : stringLiteralFqNames) {
            normalizedLiterals.add(lit.indexOf('$') >= 0 ? lit.replace('$', '.') : lit);
        }
        var bytecode = BytecodeRefScanner.scanDirs(otherClassesDirs);
        return new ExternalRefs(
                resourceFqNames,
                normalizedLiterals,
                scanned.otherLangIdentifiers(),
                scanned.serviceProviders(),
                bytecode.types(),
                bytecode.crossPackageTypes(),
                bytecode.methods(),
                bytecode.fields(),
                bytecode.implementorsBySuperFq(),
                bytecode.scannedOtherBytecode(),
                scanned.graphqlTypeFields()
        );
    }

    private static boolean isFullApMode() {
        String env = System.getenv("JAKIRI_FULL_AP");
        return "1".equals(env) || "true".equalsIgnoreCase(env);
    }

    private static Map<Path, String> normalizeOverrides(Map<Path, String> fileOverrides) {
        if (fileOverrides == null || fileOverrides.isEmpty()) {
            return Map.of();
        }
        var out = new TreeMap<Path, String>();
        for (var e : fileOverrides.entrySet()) {
            out.put(e.getKey().toAbsolutePath().normalize(), e.getValue());
        }
        return out;
    }

    private static Set<Path> normalizeDeleted(Set<Path> deletedFiles) {
        if (deletedFiles == null || deletedFiles.isEmpty()) {
            return Set.of();
        }
        var out = new TreeSet<Path>();
        for (Path p : deletedFiles) {
            out.add(p.toAbsolutePath().normalize());
        }
        return out;
    }
}
