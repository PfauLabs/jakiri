package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.deslop.jvm.bytecode.BytecodeRefScanner;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.deslop.jvm.scan.ExternalResourceScanner;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.ConfigEntry;
import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.Baseline;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BatchOutcome;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BatchResult;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.ExecutionEnv;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.ExecutionMode;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.SubgraphRequest;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.UnitGraph.PartialUnitPlan;
import io.pfaulabs.jakiri.semantic.UnitGraph.UpstreamDelta;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Runs javac across every unit of a [BuildModel] in topological order using an in-memory
/// file manager, extracting deterministic [ProgramFacts] without writing into the analyzed
/// project.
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
        var activeCache = overlay.isEmpty() && cache.isEnabled() ? cache : null;
        var env = buildEnv(model, activeCache, semanticModels);

        var batch = JavacBatchRunner.executeSubgraph(
                new SubgraphRequest(env, graph, graph.fullSubgraph(), Baseline.EMPTY, overlay, ExecutionMode.EXTRACT));
        return assembleProgramFacts(
                model, graph.ordered(), batch.unitFacts(), batch.stringLiteralsByFile(), batch.notes());
    }

    /// Opens a reusable incremental extraction session over `model`. The initial whole-program
    /// extraction retains baseline per-unit sources, facts, and non-leaf bytecode indices so
    /// subsequent [Session#diagnoseAndCommit] and [Session#reextract] calls only
    /// recompile the affected unit subgraph.
    public static Session openSession(BuildModel model, SemanticModels semanticModels) {
        return openSessionWithCache(model, UnitCache.defaultInstance(), semanticModels);
    }

    static Session openSessionWithCache(BuildModel model, UnitCache cache, SemanticModels semanticModels) {
        var graph = UnitGraph.of(model.units());
        var activeCache = cache.isEnabled() ? cache : null;
        var env = buildEnv(model, activeCache, semanticModels);

        var batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                env, graph, graph.fullSubgraph(), Baseline.EMPTY, Overlay.EMPTY, ExecutionMode.EXTRACT_BASELINE));
        var initial = assembleProgramFacts(
                model, graph.ordered(), batch.unitFacts(), batch.stringLiteralsByFile(), batch.notes());
        return new Session(model, env.withoutCache(), initial, graph, batch);
    }

    /// Stateful single-threaded incremental compilation session supporting fast affected-subgraph
    /// diagnostics with bytecode checkpointing and incremental fact re-extraction over in-memory overlays.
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
        private final Map<String, Map<String, Set<String>>> checkpointLiteralsByFile;
        private final Map<String, List<String>> checkpointNotes;
        private final UnitGraph.FileDepIndex fileDepIndex;
        private final Map<String, Overlay> unitOverlays = new TreeMap<>();
        private final Map<String, UpstreamDelta> pendingUpstreamByUnit = new TreeMap<>();
        private final Set<String> partialCommittedUnits = new TreeSet<>();
        private boolean incrementalVerifyEnabled = true;

        public record CompileStats(
                int diagnoseCompiles,
                int partialUnits,
                int fullUnits,
                int compiledFiles,
                int totalFiles,
                int reextractCompiles) {}

        private int diagnoseCompileCount;
        private int diagnosePartialUnitCount;
        private int diagnoseFullUnitCount;
        private int diagnoseCompiledFileCount;
        private int diagnoseTotalFileCount;
        private int reextractCompileCount;

        // jakiri-ignore[unread-property]: tests assert how many files an incremental verification compiles
        @Getter(AccessLevel.PACKAGE)
        @Accessors(fluent = true)
        private int lastDiagnoseCompiledFiles;

        public CompileStats compileStats() {
            return new CompileStats(
                    diagnoseCompileCount,
                    diagnosePartialUnitCount,
                    diagnoseFullUnitCount,
                    diagnoseCompiledFileCount,
                    diagnoseTotalFileCount,
                    reextractCompileCount);
        }

        private Session(
                BuildModel model, ExecutionEnv env, ProgramFacts initialFacts, UnitGraph graph, BatchResult baseline) {
            this.model = model;
            this.env = env;
            this.initialFacts = initialFacts;
            this.graph = graph;
            this.baseline = baseline;
            this.checkpointIndices = new TreeMap<>(baseline.indices());
            this.checkpointUnitFacts = new TreeMap<>(baseline.unitFacts());
            this.checkpointLiteralsByFile = new TreeMap<>(baseline.stringLiteralsByFile());
            this.checkpointNotes = new TreeMap<>(baseline.notes());
            this.fileDepIndex = UnitGraph.FileDepIndex.build(baseline.unitFacts(), baseline.sources());
            this.pathToUnitIds = indexPathsToUnits(baseline.sources());
            this.normalizedSourceDirs = indexNormalizedSourceDirs(graph.ordered());
        }

        /// Disables file-level incremental compilation for subsequent verify rounds and resets the
        /// checkpoint to the baseline snapshot so fallback verification runs full-unit compiles.
        public void disableIncrementalVerify() {
            this.incrementalVerifyEnabled = false;
            this.checkpointIndices.clear();
            this.checkpointIndices.putAll(baseline.indices());
            this.checkpointUnitFacts.clear();
            this.checkpointUnitFacts.putAll(baseline.unitFacts());
            this.checkpointLiteralsByFile.clear();
            this.checkpointLiteralsByFile.putAll(baseline.stringLiteralsByFile());
            this.checkpointNotes.clear();
            this.checkpointNotes.putAll(baseline.notes());
            this.unitOverlays.clear();
            this.pendingUpstreamByUnit.clear();
            this.partialCommittedUnits.clear();
        }

        List<String> diagnose(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            return diagnoseInternal(fileOverrides, deletedFiles, false);
        }

        /// Verifies the candidate overlay against the current committed checkpoint; when units compile
        /// successfully, advances their per-unit checkpoints so subsequent rounds only recompile the
        /// delta relative to the latest verified state.
        public List<String> diagnoseAndCommit(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            return diagnoseInternal(fileOverrides, deletedFiles, true);
        }

        private List<String> diagnoseInternal(
                Map<Path, String> fileOverrides, Set<Path> deletedFiles, boolean commitOnSuccess) {
            var overlay = Overlay.of(fileOverrides, deletedFiles);
            var slicedByUnit = new TreeMap<String, Overlay>();
            var changedPathsByUnit = diffUnitsAgainstCheckpoint(overlay, slicedByUnit);
            var directlyAffected = new TreeSet<>(changedPathsByUnit.keySet());
            directlyAffected.addAll(pendingUpstreamByUnit.keySet());
            if (directlyAffected.isEmpty()) {
                return List.of();
            }
            var affected = graph.affectedClosure(directlyAffected);
            var subgraph = graph.subgraph(affected);
            var planResult = incrementalVerifyEnabled
                    ? fileDepIndex.plan(
                            graph,
                            subgraph,
                            changedPathsByUnit,
                            pendingUpstreamByUnit,
                            overlay.deleted(),
                            normalizedSourceDirs,
                            checkpointIndices)
                    : new UnitGraph.PlanResult(Map.of(), Map.of());
            var partialPlans = planResult.partialPlans();

            var compiledFiles = 0;
            var totalFiles = 0;
            for (var id : affected) {
                var unitTotal = baseline.sources().getOrDefault(id, List.of()).size();
                totalFiles += unitTotal;
                var plan = partialPlans.get(id);
                if (plan != null) {
                    compiledFiles += plan.compileRelPaths().size();
                    diagnosePartialUnitCount++;
                } else {
                    compiledFiles += unitTotal;
                    diagnoseFullUnitCount++;
                }
            }
            lastDiagnoseCompiledFiles = compiledFiles;
            diagnoseCompiledFileCount += compiledFiles;
            diagnoseTotalFileCount += totalFiles;
            diagnoseCompileCount++;

            var mode = commitOnSuccess ? ExecutionMode.DIAGNOSE_COMMIT : ExecutionMode.DIAGNOSE;
            var outcome = JavacBatchRunner.executeSubgraphOutcome(new SubgraphRequest(
                    env,
                    graph,
                    subgraph,
                    new Baseline(checkpointIndices, baseline.sources()),
                    overlay,
                    mode,
                    partialPlans));

            if (commitOnSuccess && (outcome.failure() == null || incrementalVerifyEnabled)) {
                commitCompletedUnits(slicedByUnit, outcome, partialPlans, planResult.exportedDeltas());
            }

            var failure = outcome.failure();
            if (failure == null) {
                return List.of();
            }
            if (failure instanceof CompilationException ce) {
                return ce.errors();
            }
            if (failure instanceof IllegalStateException ise && ise.getCause() instanceof IOException) {
                var msg = ise.getMessage();
                return List.of(msg != null ? msg : ise.toString());
            }
            JavacOptions.rethrowFailure(failure);
            return List.of();
        }

        private void commitCompletedUnits(
                Map<String, Overlay> slicedByUnit,
                BatchOutcome outcome,
                Map<String, PartialUnitPlan> partialPlans,
                Map<String, UpstreamDelta> exportedDeltas) {
            var completed = outcome.completedUnitIds();
            if (completed.isEmpty()) {
                return;
            }
            var batch = outcome.result();
            for (var id : completed) {
                unitOverlays.put(id, slicedByUnit.getOrDefault(id, Overlay.EMPTY));
                pendingUpstreamByUnit.remove(id);
                var plan = partialPlans.get(id);
                if (plan != null) {
                    var updatedIdx = batch.indices().get(id);
                    if (updatedIdx != null && !updatedIdx.isEmpty()) {
                        checkpointIndices.put(id, updatedIdx);
                    } else {
                        checkpointIndices.remove(id);
                    }
                    var partialFacts = batch.unitFacts().get(id);
                    if (JavacOptions.hasUnexpectedGenerated(partialFacts)) {
                        partialCommittedUnits.add(id);
                    } else {
                        var replacedFiles = new TreeSet<>(plan.compileRelPaths());
                        replacedFiles.addAll(plan.deletedRelPaths());
                        if (!replacedFiles.isEmpty()) {
                            var baseFacts = checkpointUnitFacts.get(id);
                            if (baseFacts != null) {
                                checkpointUnitFacts.put(
                                        id, JavacOptions.mergeUnitFacts(baseFacts, partialFacts, replacedFiles));
                            } else {
                                partialCommittedUnits.add(id);
                                continue;
                            }
                            var baseLits = checkpointLiteralsByFile.getOrDefault(id, Map.of());
                            checkpointLiteralsByFile.put(
                                    id,
                                    JavacOptions.mergeStringLiterals(
                                            baseLits,
                                            batch.stringLiteralsByFile().get(id),
                                            replacedFiles));
                        }
                        partialCommittedUnits.remove(id);
                    }
                } else {
                    checkpointIndices.remove(id);
                    checkpointUnitFacts.remove(id);
                    checkpointLiteralsByFile.remove(id);
                    checkpointNotes.remove(id);
                    partialCommittedUnits.remove(id);
                    var fullIdx = batch.indices().get(id);
                    if (fullIdx != null) checkpointIndices.put(id, fullIdx);
                    var fullFacts = batch.unitFacts().get(id);
                    if (fullFacts != null) checkpointUnitFacts.put(id, fullFacts);
                    var fullLits = batch.stringLiteralsByFile().get(id);
                    if (fullLits != null) checkpointLiteralsByFile.put(id, fullLits);
                    var fullNotes = batch.notes().get(id);
                    if (fullNotes != null) checkpointNotes.put(id, fullNotes);
                }
            }
            if (outcome.failure() != null) {
                for (var id : completed) {
                    var delta = exportedDeltas.getOrDefault(id, UpstreamDelta.EMPTY);
                    if (delta.isEmpty()) {
                        continue;
                    }
                    for (var u : graph.ordered()) {
                        var depId = u.unitId();
                        if (!completed.contains(depId)
                                && graph.transDeps()
                                        .getOrDefault(depId, Set.of())
                                        .contains(id)) {
                            pendingUpstreamByUnit.merge(depId, delta, UpstreamDelta::merge);
                        }
                    }
                }
            }
        }

        public ProgramFacts reextract(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            var overlay = Overlay.of(fileOverrides, deletedFiles);
            if (overlay.isEmpty()
                    && unitOverlays.isEmpty()
                    && pendingUpstreamByUnit.isEmpty()
                    && partialCommittedUnits.isEmpty()) {
                return initialFacts;
            }
            var seeds = new TreeSet<String>(partialCommittedUnits);
            seeds.addAll(pendingUpstreamByUnit.keySet());
            seeds.addAll(diffUnitsAgainstCheckpoint(overlay, null).keySet());
            if (seeds.isEmpty()) {
                return assembleProgramFacts(
                        model, graph.ordered(), checkpointUnitFacts, checkpointLiteralsByFile, checkpointNotes);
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
            var mergedLiterals = new TreeMap<>(checkpointLiteralsByFile);
            var mergedNotes = new TreeMap<>(checkpointNotes);
            for (var id : affected) {
                mergedFacts.remove(id);
                mergedLiterals.remove(id);
                mergedNotes.remove(id);
            }
            mergedFacts.putAll(batch.unitFacts());
            mergedLiterals.putAll(batch.stringLiteralsByFile());
            mergedNotes.putAll(batch.notes());

            return assembleProgramFacts(model, graph.ordered(), mergedFacts, mergedLiterals, mergedNotes);
        }

        private Map<String, Set<Path>> diffUnitsAgainstCheckpoint(
                Overlay overlay, @Nullable Map<String, Overlay> slicedOut) {
            var changed = new TreeMap<String, Set<Path>>();
            for (var u : graph.ordered()) {
                var id = u.unitId();
                var sliced = sliceOverlayForUnit(overlay, id);
                if (slicedOut != null) {
                    slicedOut.put(id, sliced);
                }
                var delta = sliced.diffPaths(unitOverlays.getOrDefault(id, Overlay.EMPTY));
                if (!delta.isEmpty()) {
                    changed.put(id, delta);
                }
            }
            return changed;
        }

        private Overlay sliceOverlayForUnit(Overlay overlay, String unitId) {
            if (overlay.isEmpty()) {
                return Overlay.EMPTY;
            }
            var unitDirs = normalizedSourceDirs.getOrDefault(unitId, List.of());
            var subOverrides = new TreeMap<Path, String>();
            for (var e : overlay.overrides().entrySet()) {
                if (belongsToUnit(e.getKey(), unitId, unitDirs)) {
                    subOverrides.put(e.getKey(), e.getValue());
                }
            }
            var subDeleted = new TreeSet<Path>();
            for (var p : overlay.deleted()) {
                if (belongsToUnit(p, unitId, unitDirs)) {
                    subDeleted.add(p);
                }
            }
            return subOverrides.isEmpty() && subDeleted.isEmpty()
                    ? Overlay.EMPTY
                    : new Overlay(subOverrides, subDeleted);
        }

        private boolean belongsToUnit(Path path, String unitId, List<Path> unitDirs) {
            var known = pathToUnitIds.get(path);
            if (known != null && known.contains(unitId)) {
                return true;
            }
            return isUnderAnyDir(path, unitDirs);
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

        static boolean isUnderAnyDir(Path path, List<Path> dirs) {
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
        return new ExecutionEnv(
                requireCompiler(),
                model.rootDir().toAbsolutePath().normalize(),
                new RunCaches(),
                isFullApMode(),
                semanticModels,
                semanticModels.fingerprint(),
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
            Map<String, Map<String, Set<String>>> literalsByUnit,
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
            var litsByFile = literalsByUnit.get(id);
            if (litsByFile != null) {
                for (var fileLits : litsByFile.values()) {
                    allStringLiteralFqNames.addAll(fileLits);
                }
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
                readConfig(model),
                ResourceReader.read(model),
                allNotes);
    }

    private static List<ConfigEntry> readConfig(BuildModel model) {
        var folders = new TreeMap<Path, String>();
        for (var unit : model.units()) {
            if (!unit.isTest()) {
                unit.resourceDirs().forEach(folder -> folders.putIfAbsent(folder, unit.projectPath()));
            }
        }
        var entries = new ArrayList<ConfigEntry>();
        folders.forEach((folder, project) -> entries.addAll(ConfigReader.read(model.rootDir(), folder, project)));
        return entries;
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
                .nativeImageMembers(scanned.nativeImageMembers())
                .nativeImageAllFieldsTypes(scanned.nativeImageAllFieldsTypes())
                .build();
    }

    private static boolean isFullApMode() {
        var env = System.getenv("JAKIRI_FULL_AP");
        return env != null && (env.equals("1") || env.equalsIgnoreCase("true"));
    }
}
