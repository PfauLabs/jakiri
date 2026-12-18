package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.deslop.jvm.bytecode.BytecodeRefScanner;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.deslop.jvm.scan.ExternalResourceScanner;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.Baseline;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BatchResult;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.ExecutionEnv;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.ExecutionMode;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.SubgraphRequest;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.Overlay;
import java.io.IOException;
import java.nio.file.Path;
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
import org.jspecify.annotations.Nullable;

/**
 * Runs javac across every unit of a {@link BuildModel} in topological order using an in-memory
 * file manager, extracting deterministic {@link ProgramFacts} without writing into the analyzed
 * project.
 */
@UtilityClass
public final class JavacExtractor {

    public static ProgramFacts extract(
            BuildModel model, Map<Path, String> fileOverrides, Set<Path> deletedFiles, SemanticModels semanticModels) {
        return extractWithCache(model, fileOverrides, deletedFiles, UnitCache.defaultInstance(), semanticModels);
    }

    static ProgramFacts extractWithCache(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles,
            UnitCache cache,
            SemanticModels semanticModels) {
        var overlay = Overlay.of(fileOverrides, deletedFiles);
        var graph = UnitGraph.of(model.units());
        var activeCache = overlay.isEmpty() && cache != null && cache.isEnabled() ? cache : null;
        var env = buildEnv(model, activeCache, semanticModels);

        var batch = JavacBatchRunner.executeSubgraph(
                new SubgraphRequest(env, graph, graph.fullSubgraph(), Baseline.EMPTY, overlay, ExecutionMode.EXTRACT));
        return assembleProgramFacts(model, graph.ordered(), batch.unitFacts(), batch.stringLiterals(), batch.notes());
    }

    /**
     * Opens a reusable incremental extraction session over {@code model}. The initial whole-program
     * extraction retains baseline per-unit sources, facts, and non-leaf bytecode indices so
     * subsequent {@link Session#diagnoseAndCommit} and {@link Session#reextract} calls only
     * recompile the affected unit subgraph.
     */
    public static Session openSession(BuildModel model, SemanticModels semanticModels) {
        return openSessionWithCache(model, UnitCache.defaultInstance(), semanticModels);
    }

    static Session openSessionWithCache(BuildModel model, UnitCache cache, SemanticModels semanticModels) {
        var graph = UnitGraph.of(model.units());
        var activeCache = cache != null && cache.isEnabled() ? cache : null;
        var env = buildEnv(model, activeCache, semanticModels);

        var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                env, graph, graph.fullSubgraph(), Baseline.EMPTY, Overlay.EMPTY, ExecutionMode.EXTRACT_BASELINE));
        var initial =
                assembleProgramFacts(model, graph.ordered(), batch.unitFacts(), batch.stringLiterals(), batch.notes());
        return new Session(model, env.withoutCache(), initial, graph, batch);
    }

    /**
     * Stateful single-threaded incremental compilation session supporting fast affected-subgraph
     * diagnostics with bytecode checkpointing and incremental fact re-extraction over in-memory overlays.
     */
    public static final class Session {
        private final BuildModel model;
        private final ExecutionEnv env;

        @Getter
        @Accessors(fluent = true)
        private final ProgramFacts initialFacts;

        private final UnitGraph graph;
        private final BatchResult baseline;
        private final Map<Path, Set<String>> pathToUnitIds;
        private final Map<String, List<Path>> normalizedSourceDirs;
        private final Map<String, UnitIndex> checkpointIndices;
        private final Map<String, UnitFacts> checkpointUnitFacts;
        private final Map<String, Set<String>> checkpointLiterals;
        private final Map<String, List<String>> checkpointNotes;
        private final UnitGraph.FileDepIndex fileDepIndex;
        private final Set<String> partialCommittedUnits = new TreeSet<>();
        private Overlay checkpointOverlay = Overlay.EMPTY;
        private boolean incrementalVerifyEnabled = true;

        @Getter
        @Accessors(fluent = true)
        private int diagnoseCompileCount;

        @Getter
        @Accessors(fluent = true)
        private int reextractCompileCount;

        @Getter
        @Accessors(fluent = true)
        private int lastDiagnoseCompiledFiles;

        private Session(
                BuildModel model, ExecutionEnv env, ProgramFacts initialFacts, UnitGraph graph, BatchResult baseline) {
            this.model = model;
            this.env = env;
            this.initialFacts = initialFacts;
            this.graph = graph;
            this.baseline = baseline;
            this.checkpointIndices = new TreeMap<>(baseline.indices());
            this.checkpointUnitFacts = new TreeMap<>(baseline.unitFacts());
            this.checkpointLiterals = new TreeMap<>(baseline.stringLiterals());
            this.checkpointNotes = new TreeMap<>(baseline.notes());
            this.fileDepIndex = UnitGraph.FileDepIndex.build(baseline.unitFacts(), baseline.sources());
            this.pathToUnitIds = indexPathsToUnits(baseline.sources());
            this.normalizedSourceDirs = indexNormalizedSourceDirs(graph.ordered());
        }

        /**
         * Disables file-level incremental compilation for subsequent verify rounds and resets the
         * checkpoint to the baseline snapshot so fallback verification runs full-unit compiles.
         */
        public void disableIncrementalVerify() {
            this.incrementalVerifyEnabled = false;
            this.checkpointIndices.clear();
            this.checkpointIndices.putAll(baseline.indices());
            this.checkpointUnitFacts.clear();
            this.checkpointUnitFacts.putAll(baseline.unitFacts());
            this.checkpointLiterals.clear();
            this.checkpointLiterals.putAll(baseline.stringLiterals());
            this.checkpointNotes.clear();
            this.checkpointNotes.putAll(baseline.notes());
            this.partialCommittedUnits.clear();
            this.checkpointOverlay = Overlay.EMPTY;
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
                Map<Path, String> fileOverrides, Set<Path> deletedFiles, boolean commitOnSuccess) {
            var overlay = Overlay.of(fileOverrides, deletedFiles);
            var changedPaths = overlay.diffPaths(checkpointOverlay);
            if (changedPaths.isEmpty()) {
                return List.of();
            }
            var affected = findAffectedUnits(changedPaths);
            if (affected.isEmpty()) {
                if (commitOnSuccess) {
                    checkpointOverlay = overlay;
                }
                return List.of();
            }
            var subgraph = graph.subgraph(affected);
            var partialPlans = incrementalVerifyEnabled
                    ? fileDepIndex.plan(subgraph, changedPaths, overlay.deleted(), checkpointIndices)
                    : Map.<String, UnitGraph.PartialUnitPlan>of();
            var compiledFiles = 0;
            for (var id : affected) {
                var plan = partialPlans.get(id);
                compiledFiles += plan != null
                        ? plan.compileRelPaths().size()
                        : baseline.sources().getOrDefault(id, List.of()).size();
            }
            lastDiagnoseCompiledFiles = compiledFiles;
            diagnoseCompileCount++;
            try {
                var mode = commitOnSuccess ? ExecutionMode.DIAGNOSE_COMMIT : ExecutionMode.DIAGNOSE;
                var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                        env,
                        graph,
                        subgraph,
                        new Baseline(checkpointIndices, baseline.sources()),
                        overlay,
                        mode,
                        partialPlans));
                if (commitOnSuccess) {
                    for (var id : affected) {
                        var plan = partialPlans.get(id);
                        if (plan != null) {
                            var updatedIdx = batch.indices().get(id);
                            if (updatedIdx != null && !updatedIdx.isEmpty()) {
                                checkpointIndices.put(id, updatedIdx);
                            } else if (!plan.baseCheckpointIndex().isEmpty()) {
                                checkpointIndices.remove(id);
                            }
                            if (!plan.compileRelPaths().isEmpty()
                                    || !plan.excludedBinaryNames().isEmpty()) {
                                partialCommittedUnits.add(id);
                            }
                        } else {
                            checkpointIndices.remove(id);
                            checkpointUnitFacts.remove(id);
                            checkpointLiterals.remove(id);
                            checkpointNotes.remove(id);
                            partialCommittedUnits.remove(id);
                            var fullIdx = batch.indices().get(id);
                            if (fullIdx != null) checkpointIndices.put(id, fullIdx);
                            var fullFacts = batch.unitFacts().get(id);
                            if (fullFacts != null) checkpointUnitFacts.put(id, fullFacts);
                            var fullLits = batch.stringLiterals().get(id);
                            if (fullLits != null) checkpointLiterals.put(id, fullLits);
                            var fullNotes = batch.notes().get(id);
                            if (fullNotes != null) checkpointNotes.put(id, fullNotes);
                        }
                    }
                    checkpointOverlay = overlay;
                }
                return List.of();
            } catch (CompilationException ce) {
                return ce.errors();
            } catch (IllegalStateException ise) {
                if (ise.getCause() instanceof IOException) {
                    var msg = ise.getMessage();
                    return List.of(msg != null ? msg : ise.toString());
                }
                throw ise;
            }
        }

        public ProgramFacts reextract(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            var overlay = Overlay.of(fileOverrides, deletedFiles);
            if (overlay.isEmpty() && partialCommittedUnits.isEmpty()) {
                return initialFacts;
            }
            var changedFromCheckpoint = overlay.diffPaths(checkpointOverlay);
            var seeds = new TreeSet<>(findAffectedUnits(changedFromCheckpoint));
            seeds.addAll(partialCommittedUnits);
            if (seeds.isEmpty()) {
                return assembleProgramFacts(
                        model, graph.ordered(), checkpointUnitFacts, checkpointLiterals, checkpointNotes);
            }
            var affected = graph.affectedClosure(seeds);
            reextractCompileCount++;
            var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                    env,
                    graph,
                    graph.subgraph(affected),
                    new Baseline(checkpointIndices, baseline.sources()),
                    overlay,
                    ExecutionMode.EXTRACT));

            var mergedFacts = new TreeMap<>(checkpointUnitFacts);
            var mergedLiterals = new TreeMap<>(checkpointLiterals);
            var mergedNotes = new TreeMap<>(checkpointNotes);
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

        private Set<String> findAffectedUnits(Set<Path> changedPaths) {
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
            return directlyAffected.isEmpty() ? Set.of() : graph.affectedClosure(directlyAffected);
        }

        private static Map<Path, Set<String>> indexPathsToUnits(
                Map<String, List<UnitSourceLoader.SourceEntry>> sources) {
            var map = new TreeMap<Path, Set<String>>();
            for (var e : sources.entrySet()) {
                for (var se : e.getValue()) {
                    map.computeIfAbsent(se.path(), k -> new TreeSet<>()).add(e.getKey());
                }
            }
            return map;
        }

        private static Map<String, List<Path>> indexNormalizedSourceDirs(List<UnitModel> units) {
            var map = new TreeMap<String, List<Path>>();
            for (var u : units) {
                var dirs = new ArrayList<Path>(
                        u.javaDirs().size() + u.generatedDirs().size());
                for (var d : u.javaDirs()) {
                    dirs.add(d.toAbsolutePath().normalize());
                }
                for (var d : u.generatedDirs()) {
                    dirs.add(d.toAbsolutePath().normalize());
                }
                map.put(u.unitId(), List.copyOf(dirs));
            }
            return map;
        }

        private static boolean isUnderAnyDir(Path path, List<Path> dirs) {
            for (var dir : dirs) {
                if (path.startsWith(dir)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static ExecutionEnv buildEnv(
            BuildModel model, @Nullable UnitCache activeCache, SemanticModels semanticModels) {
        var models = semanticModels != null ? semanticModels : SemanticModels.EMPTY;
        return new ExecutionEnv(
                requireCompiler(),
                model.rootDir().toAbsolutePath().normalize(),
                new RunCaches(),
                isFullApMode(),
                models,
                models.fingerprint(),
                activeCache);
    }

    private static JavaCompiler requireCompiler() {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler available; jakiri requires a JDK 21+ (not a JRE)");
        }
        return compiler;
    }

    private static ProgramFacts assembleProgramFacts(
            BuildModel model,
            List<UnitModel> ordered,
            Map<String, UnitFacts> factsByUnit,
            Map<String, Set<String>> literalsByUnit,
            Map<String, List<String>> notesByUnit) {
        var unitFacts = new ArrayList<UnitFacts>(ordered.size());
        var allStringLiteralFqNames = new TreeSet<String>();
        var allNotes = new ArrayList<String>();
        for (var u : ordered) {
            var id = u.unitId();
            var uf = factsByUnit.get(id);
            if (uf != null) {
                unitFacts.add(uf);
            }
            var lits = literalsByUnit.get(id);
            if (lits != null) {
                allStringLiteralFqNames.addAll(lits);
            }
            var unitNotes = notesByUnit.get(id);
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
                allNotes);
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
                resourceDirs, otherSourceDirs, ExternalResourceScanner.JAVA_SIBLING_EXTENSIONS);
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
        return ExternalRefs.builder()
                .resourceFqNames(resourceFqNames)
                .stringLiteralFqNames(normalizedLiterals)
                .otherLangIdentifiers(scanned.otherLangIdentifiers())
                .serviceProviders(scanned.serviceProviders())
                .bytecodeTypes(bytecode.types())
                .bytecodeCrossPackageTypes(bytecode.crossPackageTypes())
                .bytecodeMethods(bytecode.methods())
                .bytecodeFields(bytecode.fields())
                .bytecodeImplementorsBySuperFq(bytecode.implementorsBySuperFq())
                .scannedOtherBytecode(bytecode.scannedOtherBytecode())
                .graphqlTypeFields(scanned.graphqlTypeFields())
                .build();
    }

    private static boolean isFullApMode() {
        var env = System.getenv("JAKIRI_FULL_AP");
        return "1".equals(env) || "true".equalsIgnoreCase(env);
    }
}
