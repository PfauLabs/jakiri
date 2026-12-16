package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BatchResult;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.BuildGraph;
import io.pfaulabs.jakiri.semantic.JavacBatchRunner.SubgraphRequest;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.JavacOptions.SourceEntry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Runs javac across every unit of a {@link BuildModel} in topological order using an in-memory
 * file manager, extracting deterministic {@link ProgramFacts} without writing into the analyzed
 * project.
 */
public final class JavacExtractor {
    private JavacExtractor() {}

    public static ProgramFacts extract(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        return extractWithCache(model, fileOverrides, deletedFiles, UnitCache.defaultInstance());
    }

    static ProgramFacts extractWithCache(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles,
            UnitCache cache
    ) {
        JavaCompiler compiler = requireCompiler();
        var normOverrides = normalizeOverrides(fileOverrides);
        var normDeleted = normalizeDeleted(deletedFiles);
        var graph = BuildGraph.of(model.units());
        var runCaches = new RunCaches();
        var activeCache = normOverrides.isEmpty() && normDeleted.isEmpty() && cache != null && cache.isEnabled()
                ? cache
                : null;

        BatchResult batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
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
                isFullApMode()
        ));
        return assembleProgramFacts(model, graph.ordered(), batch.unitFacts(), batch.stringLiterals(), batch.notes());
    }

    /**
     * Fast diagnostics-only compilation over an in-memory source overlay, used to verify candidate
     * edits without touching disk or Gradle.
     */
    static List<String> diagnose(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return List.of("No system Java compiler available");
        }
        var normOverrides = normalizeOverrides(fileOverrides);
        var normDeleted = normalizeDeleted(deletedFiles);
        var graph = BuildGraph.of(model.units());
        var runCaches = new RunCaches();
        try {
            JavacBatchRunner.executeSubgraph(new SubgraphRequest(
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
                    false,
                    false,
                    false,
                    null,
                    runCaches,
                    isFullApMode()
            ));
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

    /**
     * Opens a reusable incremental extraction session over {@code model}. The initial whole-program
     * extraction retains baseline per-unit sources, facts, and non-leaf bytecode indices so
     * subsequent {@link Session#diagnose} and {@link Session#reextract} calls only recompile the
     * affected unit subgraph.
     */
    public static Session openSession(BuildModel model) {
        return openSessionWithCache(model, UnitCache.defaultInstance());
    }

    static Session openSessionWithCache(BuildModel model, UnitCache cache) {
        JavaCompiler compiler = requireCompiler();
        var graph = BuildGraph.of(model.units());
        var runCaches = new RunCaches();
        var activeCache = cache != null && cache.isEnabled() ? cache : null;
        boolean fullAp = isFullApMode();

        BatchResult batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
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
                fullAp
        ));
        ProgramFacts initial = assembleProgramFacts(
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
                fullAp
        );
    }

    /**
     * Immutable baseline compilation session supporting fast affected-subgraph diagnostics and
     * incremental fact re-extraction over in-memory overlays.
     */
    public static final class Session {
        private final BuildModel model;
        private final JavaCompiler compiler;
        private final ProgramFacts initialFacts;
        private final BuildGraph graph;
        private final Map<String, List<SourceEntry>> baseSources;
        private final Map<String, UnitIndex> baseIndices;
        private final Map<String, UnitFacts> baseUnitFacts;
        private final Map<String, Set<String>> baseStringLiterals;
        private final Map<String, List<String>> baseNotes;
        private final Map<Path, Set<String>> pathToUnitIds;
        private final Map<String, List<Path>> normalizedSourceDirs;
        private final RunCaches runCaches;
        private final boolean fullApMode;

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
                boolean fullApMode
        ) {
            this.model = model;
            this.compiler = compiler;
            this.initialFacts = initialFacts;
            this.graph = graph;
            this.baseSources = baseSources;
            this.baseIndices = baseIndices;
            this.baseUnitFacts = baseUnitFacts;
            this.baseStringLiterals = baseStringLiterals;
            this.baseNotes = baseNotes;
            this.runCaches = runCaches;
            this.fullApMode = fullApMode;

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

        public ProgramFacts initialFacts() {
            return initialFacts;
        }

        public List<String> diagnose(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            var normOverrides = normalizeOverrides(fileOverrides);
            var normDeleted = normalizeDeleted(deletedFiles);
            var affected = computeAffectedUnits(normOverrides, normDeleted);
            if (affected.isEmpty()) {
                return List.of();
            }
            var sub = buildAffectedSubgraph(affected);
            try {
                JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                        compiler,
                        model.rootDir(),
                        sub.ordered(),
                        graph.byId(),
                        sub.directDeps(),
                        sub.reverseDeps(),
                        graph.transDeps(),
                        graph.hasCycle(),
                        baseIndices,
                        baseSources,
                        normOverrides,
                        normDeleted,
                        false,
                        false,
                        false,
                        null,
                        runCaches,
                        fullApMode
                ));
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
            var sub = buildAffectedSubgraph(affected);
            BatchResult batch = JavacBatchRunner.executeSubgraph(new SubgraphRequest(
                    compiler,
                    model.rootDir(),
                    sub.ordered(),
                    graph.byId(),
                    sub.directDeps(),
                    sub.reverseDeps(),
                    graph.transDeps(),
                    graph.hasCycle(),
                    baseIndices,
                    baseSources,
                    normOverrides,
                    normDeleted,
                    true,
                    false,
                    false,
                    null,
                    runCaches,
                    fullApMode
            ));

            var mergedFacts = new TreeMap<String, UnitFacts>(baseUnitFacts);
            var mergedLiterals = new TreeMap<String, Set<String>>(baseStringLiterals);
            var mergedNotes = new TreeMap<String, List<String>>(baseNotes);
            for (String id : affected) {
                mergedFacts.remove(id);
                mergedLiterals.remove(id);
                mergedNotes.remove(id);
            }
            mergedFacts.putAll(batch.unitFacts());
            mergedLiterals.putAll(batch.stringLiterals());
            mergedNotes.putAll(batch.notes());

            return assembleProgramFacts(model, graph.ordered(), mergedFacts, mergedLiterals, mergedNotes);
        }

        private Set<String> computeAffectedUnits(Map<Path, String> normOverrides, Set<Path> normDeleted) {
            if (normOverrides.isEmpty() && normDeleted.isEmpty()) {
                return Set.of();
            }
            var directlyAffected = new TreeSet<String>();
            var changedPaths = new TreeSet<Path>();
            changedPaths.addAll(normOverrides.keySet());
            changedPaths.addAll(normDeleted);

            for (Path p : changedPaths) {
                Set<String> known = pathToUnitIds.get(p);
                if (known != null) {
                    directlyAffected.addAll(known);
                }
                for (var e : normalizedSourceDirs.entrySet()) {
                    if (directlyAffected.contains(e.getKey())) {
                        continue;
                    }
                    for (Path dir : e.getValue()) {
                        if (p.startsWith(dir)) {
                            directlyAffected.add(e.getKey());
                            break;
                        }
                    }
                }
            }
            if (directlyAffected.isEmpty()) {
                return Set.of();
            }

            var closure = new TreeSet<String>();
            Deque<String> queue = new ArrayDeque<>(directlyAffected);
            while (!queue.isEmpty()) {
                String id = queue.poll();
                if (!closure.add(id)) {
                    continue;
                }
                for (String dependent : graph.reverseDeps().getOrDefault(id, Set.of())) {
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
        var externalRefs = ExternalScanner.scan(model, allStringLiteralFqNames);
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
