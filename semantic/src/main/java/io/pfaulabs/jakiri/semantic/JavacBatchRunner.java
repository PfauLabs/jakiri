package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.JavacOptions.CompilerOptions;
import io.pfaulabs.jakiri.semantic.JavacOptions.FmKey;
import io.pfaulabs.jakiri.semantic.JavacOptions.FmPool;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.JavacOptions.SourceEntry;
import io.pfaulabs.jakiri.semantic.UnitCache.CachedUnit;
import io.pfaulabs.jakiri.semantic.UnitCache.SourceInput;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;

/**
 * Dependency graph builder and bounded-parallel DAG compiler executing {@link JavacTask} across a
 * {@link BuildModel} subgraph with in-memory bytecode handoff and async disk cache writes.
 */
final class JavacBatchRunner {
    private static final int CACHE_WRITER_QUEUE_CAPACITY = 32;

    record BuildGraph(
            Map<String, UnitModel> byId,
            Map<String, Set<String>> directDeps,
            Map<String, Set<String>> reverseDeps,
            Map<String, Set<String>> transDeps,
            List<UnitModel> ordered,
            boolean hasCycle
    ) {
        static BuildGraph of(List<UnitModel> units) {
            var byId = new TreeMap<String, UnitModel>();
            for (var u : units) {
                byId.put(u.unitId(), u);
            }
            var directDeps = buildDirectDeps(units, byId);
            var reverseDeps = buildReverseDeps(byId.keySet(), directDeps);
            var transDeps = new TreeMap<String, Set<String>>();
            for (String id : byId.keySet()) {
                transDeps.put(id, transitiveDependencyIds(id, directDeps));
            }
            var topo = topologicalOrderKahn(byId, directDeps, reverseDeps);
            return new BuildGraph(byId, directDeps, reverseDeps, transDeps, topo.ordered(), topo.hasCycle());
        }
    }

    private record TopoResult(List<UnitModel> ordered, boolean hasCycle) {}

    record BatchResult(
            Map<String, UnitFacts> unitFacts,
            Map<String, Set<String>> stringLiterals,
            Map<String, List<String>> notes,
            Map<String, UnitIndex> indices,
            Map<String, List<SourceEntry>> sources
    ) {}

    record SubgraphRequest(
            JavaCompiler compiler,
            Path rootDir,
            List<UnitModel> targetOrdered,
            Map<String, UnitModel> byId,
            Map<String, Set<String>> targetDirectDeps,
            Map<String, Set<String>> targetReverseDeps,
            Map<String, Set<String>> fullTransDeps,
            boolean hasCycle,
            Map<String, UnitIndex> baselineIndices,
            Map<String, List<SourceEntry>> baselineSources,
            Map<Path, String> normOverrides,
            Set<Path> normDeleted,
            boolean extractFacts,
            boolean retainNonLeafIndices,
            boolean retainSources,
            UnitCache unitCache,
            RunCaches runCaches,
            boolean fullApMode,
            SemanticModels semanticModels,
            String semanticModelsFingerprint
    ) {}

    private record UnitOutcome(
            String unitId, UnitFacts facts, UnitIndex index, Path classDir, String abiHash,
            Set<String> stringLiteralFqNames, List<String> notes, List<SourceEntry> sources, Throwable failure
    ) {
        static UnitOutcome failed(String unitId, Throwable failure) {
            return new UnitOutcome(unitId, null, UnitIndex.EMPTY, null, "", Set.of(), List.of(), List.of(), failure);
        }
    }

    private record UpstreamSnapshot(List<UnitIndex> indices, List<Path> classDirs, Map<String, String> abiHashes) {}

    private record UnitSources(
            List<SourceEntry> all, List<SourceEntry> compile, List<SourceEntry> moduleInfos, boolean compileModuleInfo
    ) {}

    private record CompiledUnit(
            UnitFacts facts, Map<String, byte[]> bytecode, Set<String> stringLiteralFqNames, List<String> notes
    ) {}

    // Immutable per-run configuration (safe to read from worker threads).
    private final SubgraphRequest req;
    private final Path jpmsScratch;
    private final FmPool fmPool;
    private final ExecutorService cacheWriter;

    // Coordinator-thread-only accumulated state.
    private final Map<String, UnitFacts> unitFacts = new TreeMap<>();
    private final Map<String, Set<String>> stringLiterals = new TreeMap<>();
    private final Map<String, List<String>> unitNotes = new TreeMap<>();
    private final Map<String, UnitIndex> unitIndices = new TreeMap<>();
    private final Map<String, Path> unitClassDirs = new TreeMap<>();
    private final Map<String, String> unitAbiHashes = new TreeMap<>();
    private final Map<String, List<SourceEntry>> retainedSources = new TreeMap<>();
    private final Map<String, Integer> remainingTransDependents = new TreeMap<>();

    private JavacBatchRunner(SubgraphRequest req, Path jpmsScratch, FmPool fmPool, ExecutorService cacheWriter) {
        this.req = req;
        this.jpmsScratch = jpmsScratch;
        this.fmPool = fmPool;
        this.cacheWriter = cacheWriter;
        if (!req.retainNonLeafIndices()) {
            for (var u : req.targetOrdered()) {
                remainingTransDependents.put(u.unitId(), 0);
            }
            for (var u : req.targetOrdered()) {
                for (String dep : req.fullTransDeps().getOrDefault(u.unitId(), Set.of())) {
                    Integer cur = remainingTransDependents.get(dep);
                    if (cur != null) {
                        remainingTransDependents.put(dep, cur + 1);
                    }
                }
            }
        }
    }

    static BatchResult executeSubgraph(SubgraphRequest req) {
        var jpmsScratch = createJpmsScratchIfNeeded(req);
        var failuresByUnit = new TreeMap<String, Throwable>();
        var workers = req.hasCycle() ? 1 : resolveWorkerCount(req.targetOrdered().size());
        var cacheWriter = (req.unitCache() != null && req.extractFacts()) ? createCacheWriter() : null;

        JavacBatchRunner runner;
        JavacOptions.pushStdoutRedirect();
        try (var fmPool = new FmPool()) {
            runner = new JavacBatchRunner(req, jpmsScratch, fmPool, cacheWriter);
            if (workers <= 1) {
                runner.runSerial(failuresByUnit);
            } else {
                runner.runParallel(workers, failuresByUnit);
            }
        } finally {
            if (cacheWriter != null) {
                drainCacheWriter(cacheWriter);
            }
            JavacOptions.popStdoutRedirect();
            if (jpmsScratch != null) {
                JavacOptions.deleteRecursively(jpmsScratch);
            }
        }

        if (!failuresByUnit.isEmpty()) {
            for (var u : req.targetOrdered()) {
                var failure = failuresByUnit.get(u.unitId());
                if (failure != null) {
                    rethrowFailure(failure);
                }
            }
        }
        return new BatchResult(
                runner.unitFacts, runner.stringLiterals, runner.unitNotes, runner.unitIndices, runner.retainedSources
        );
    }

    private static Path createJpmsScratchIfNeeded(SubgraphRequest req) {
        if (!JavacOptions.hasAnyModuleInfo(req.targetOrdered(), req.normDeleted(), req.baselineSources())) {
            return null;
        }
        try {
            return Files.createTempDirectory("jakiri-jpms-");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create JPMS scratch directory: " + e.getMessage(), e);
        }
    }

    private static ExecutorService createCacheWriter() {
        return new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(CACHE_WRITER_QUEUE_CAPACITY),
                r -> {
                    var t = new Thread(r, "jakiri-cache-writer");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }

    private void runSerial(Map<String, Throwable> failuresByUnit) {
        for (var unit : req.targetOrdered()) {
            var id = unit.unitId();
            var needBytecode = needsBytecode(id);
            var upstream = buildUpstreamSnapshot(id);
            try {
                recordOutcome(compileOneUnit(unit, upstream, needBytecode), needBytecode);
            } catch (Throwable t) {
                failuresByUnit.put(id, t);
                break;
            }
        }
    }

    private void runParallel(int workers, Map<String, Throwable> failuresByUnit) {
        var inDegree = new TreeMap<String, Integer>();
        var ready = new PriorityQueue<String>();
        for (var u : req.targetOrdered()) {
            var deg = req.targetDirectDeps().getOrDefault(u.unitId(), Set.of()).size();
            inDegree.put(u.unitId(), deg);
            if (deg == 0) {
                ready.add(u.unitId());
            }
        }

        var completed = new LinkedBlockingQueue<UnitOutcome>();
        var inFlight = 0;
        var executor = Executors.newFixedThreadPool(workers, r -> {
            var t = new Thread(r, "jakiri-javac-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            while (!ready.isEmpty() || inFlight > 0) {
                while (!ready.isEmpty()) {
                    submitUnit(ready.poll(), executor, completed);
                    inFlight++;
                }
                var outcome = completed.take();
                inFlight--;
                handleParallelCompletion(outcome, inDegree, ready, failuresByUnit);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during javac extraction", ie);
        } finally {
            shutdownExecutor(executor);
        }
    }

    private void submitUnit(String unitId, ExecutorService executor, LinkedBlockingQueue<UnitOutcome> completed) {
        var unit = req.byId().get(unitId);
        var needBytecode = needsBytecode(unitId);
        var upstream = buildUpstreamSnapshot(unitId);
        executor.submit(() -> {
            try {
                completed.put(compileOneUnit(unit, upstream, needBytecode));
            } catch (Throwable t) {
                try {
                    completed.put(UnitOutcome.failed(unitId, t));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        });
    }

    private void handleParallelCompletion(
            UnitOutcome outcome,
            Map<String, Integer> inDegree,
            PriorityQueue<String> ready,
            Map<String, Throwable> failuresByUnit
    ) {
        var doneId = outcome.unitId();
        if (outcome.failure() != null) {
            failuresByUnit.put(doneId, outcome.failure());
            return;
        }
        recordOutcome(outcome, needsBytecode(doneId));
        for (var dependent : req.targetReverseDeps().getOrDefault(doneId, Set.of())) {
            var rem = inDegree.get(dependent) - 1;
            inDegree.put(dependent, rem);
            if (rem == 0) {
                ready.add(dependent);
            }
        }
    }

    private boolean needsBytecode(String unitId) {
        return !req.targetReverseDeps().getOrDefault(unitId, Set.of()).isEmpty();
    }

    private static void shutdownExecutor(ExecutorService executor) {
        executor.shutdownNow();
        var wasInterrupted = Thread.interrupted();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            wasInterrupted = true;
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void drainCacheWriter(ExecutorService cacheWriter) {
        if (Thread.currentThread().isInterrupted()) {
            cacheWriter.shutdownNow();
            return;
        }
        cacheWriter.shutdown();
        try {
            while (!cacheWriter.awaitTermination(1, TimeUnit.MINUTES)) {
                // Keep waiting until all queued cache writes flush to disk.
            }
        } catch (InterruptedException ie) {
            cacheWriter.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private UpstreamSnapshot buildUpstreamSnapshot(String unitId) {
        Set<String> depIds = req.fullTransDeps().getOrDefault(unitId, Set.of());
        if (depIds.isEmpty()) {
            return new UpstreamSnapshot(List.of(), List.of(), Map.of());
        }
        var indices = new ArrayList<UnitIndex>(depIds.size());
        var dirs = new ArrayList<Path>();
        var abis = new TreeMap<String, String>();
        for (String depId : depIds) {
            UnitIndex idx = unitIndices.get(depId);
            boolean fromBaseline = false;
            if (idx == null) {
                idx = req.baselineIndices().get(depId);
                fromBaseline = idx != null;
            }
            if (idx != null && !idx.isEmpty()) indices.add(idx);
            if (jpmsScratch != null) {
                Path dir = unitClassDirs.get(depId);
                if (dir == null && fromBaseline && !idx.isEmpty()) {
                    dir = JavacOptions.writeExplodedClasses(jpmsScratch, depId, idx.rawClasses());
                    unitClassDirs.put(depId, dir);
                }
                if (dir != null) dirs.add(dir);
            }
            String abi = unitAbiHashes.get(depId);
            abis.put(depId, abi != null ? abi : "");
        }
        return new UpstreamSnapshot(List.copyOf(indices), List.copyOf(dirs), abis);
    }

    private void recordOutcome(UnitOutcome out, boolean needBytecode) {
        String id = out.unitId();
        if (out.facts() != null) unitFacts.put(id, out.facts());
        stringLiterals.put(id, out.stringLiteralFqNames());
        unitNotes.put(id, out.notes());
        if (needBytecode && !out.index().isEmpty()) unitIndices.put(id, out.index());
        if (out.classDir() != null) unitClassDirs.put(id, out.classDir());
        unitAbiHashes.put(id, out.abiHash());
        if (req.retainSources()) retainedSources.put(id, out.sources());

        // Evict upstream bytecode as soon as its last transitive dependent completes.
        if (!req.retainNonLeafIndices()) {
            for (String depId : req.fullTransDeps().getOrDefault(id, Set.of())) {
                Integer rem = remainingTransDependents.get(depId);
                if (rem != null) {
                    int next = rem - 1;
                    remainingTransDependents.put(depId, next);
                    if (next == 0) unitIndices.remove(depId);
                }
            }
        }
    }

    private static void rethrowFailure(Throwable failure) {
        if (failure instanceof CompilationException ce) throw ce;
        if (failure instanceof RuntimeException re) throw re;
        if (failure instanceof Error err) throw err;
        throw new IllegalStateException("Unit extraction failed: " + failure.getMessage(), failure);
    }

    private UnitOutcome compileOneUnit(UnitModel unit, UpstreamSnapshot upstream, boolean needBytecode) {
        var sources = req.baselineSources() != null
                ? JavacOptions.applyOverlayToBaseline(
                        req.rootDir(), unit, req.baselineSources().getOrDefault(unit.unitId(), List.of()),
                        req.normOverrides(), req.normDeleted())
                : JavacOptions.collectUnitSources(req.rootDir(), unit, req.normOverrides(), req.normDeleted());

        if (sources.isEmpty()) {
            return emptyOutcome(unit, sources);
        }
        var unitSources = partitionSources(unit, sources);
        if (unitSources.compile().isEmpty()) {
            return emptyOutcome(unit, sources);
        }

        var unitCache = req.unitCache();
        var cacheKey = computeCacheKeyIfEnabled(unit, sources, upstream, needBytecode, unitCache);
        if (cacheKey != null) {
            var hit = unitCache.get(cacheKey);
            if (hit != null) {
                return buildUnitOutcome(
                        unit, hit.facts(), hit.bytecode(), hit.abiHash(),
                        hit.stringLiteralFqNames(), hit.notes(), sources, needBytecode
                );
            }
        }

        var compiled = compileWithJavac(unit, unitSources, upstream, needBytecode);
        var bytecode = compiled.bytecode();
        var abiHash = (needBytecode && unitCache != null) ? AbiHasher.hash(bytecode) : "";

        if (cacheKey != null && cacheWriter != null) {
            var entry = new CachedUnit(
                    compiled.facts(), compiled.stringLiteralFqNames(), compiled.notes(), abiHash, bytecode
            );
            cacheWriter.execute(() -> unitCache.put(cacheKey, entry));
        }
        return buildUnitOutcome(
                unit, compiled.facts(), bytecode, abiHash,
                compiled.stringLiteralFqNames(), compiled.notes(), sources, needBytecode
        );
    }

    private String computeCacheKeyIfEnabled(
            UnitModel unit,
            List<SourceEntry> sources,
            UpstreamSnapshot upstream,
            boolean needBytecode,
            UnitCache unitCache
    ) {
        if (unitCache == null || !req.extractFacts()) {
            return null;
        }
        var sourceInputs = new ArrayList<SourceInput>(sources.size());
        for (var s : sources) {
            sourceInputs.add(new SourceInput(s.relPath(), s.generated(), s.content()));
        }
        return unitCache.computeKey(
                unit, sourceInputs, needBytecode, req.fullApMode(),
                req.semanticModelsFingerprint(), upstream.abiHashes(), req.runCaches().fileMeta
        );
    }

    private UnitOutcome buildUnitOutcome(
            UnitModel unit,
            UnitFacts facts,
            Map<String, byte[]> bytecode,
            String abiHash,
            Set<String> stringLiterals,
            List<String> notes,
            List<SourceEntry> sources,
            boolean needBytecode
    ) {
        var idx = needBytecode ? UnitIndex.of(bytecode) : UnitIndex.EMPTY;
        var classDir = (jpmsScratch != null && needBytecode && !bytecode.isEmpty())
                ? JavacOptions.writeExplodedClasses(jpmsScratch, unit.unitId(), bytecode)
                : null;
        return new UnitOutcome(
                unit.unitId(), facts, idx, classDir, abiHash,
                stringLiterals, notes, req.retainSources() ? sources : List.of(), null
        );
    }

    private UnitOutcome emptyOutcome(UnitModel unit, List<SourceEntry> sources) {
        UnitFacts emptyFacts = req.extractFacts() ? JavacOptions.emptyUnitFacts(unit, req.runCaches()) : null;
        return new UnitOutcome(
                unit.unitId(), emptyFacts, UnitIndex.EMPTY, null, "",
                Set.of(), List.of(), req.retainSources() ? sources : List.of(), null
        );
    }

    private static UnitSources partitionSources(UnitModel unit, List<SourceEntry> sources) {
        var effectiveRel = JavacOptions.effectiveRelease(unit);
        var moduleInfos = new ArrayList<SourceEntry>();
        for (var s : sources) {
            if (s.path().getFileName().toString().equals("module-info.java")) {
                moduleInfos.add(s);
            }
        }
        boolean compileModuleInfo = !moduleInfos.isEmpty() && (effectiveRel == null || effectiveRel >= 9);
        if (compileModuleInfo || moduleInfos.isEmpty()) {
            return new UnitSources(sources, sources, moduleInfos, compileModuleInfo);
        }
        var compile = new ArrayList<SourceEntry>(sources.size() - moduleInfos.size());
        for (var s : sources) {
            if (!s.path().getFileName().toString().equals("module-info.java")) {
                compile.add(s);
            }
        }
        return new UnitSources(sources, compile, moduleInfos, false);
    }

    private CompiledUnit compileWithJavac(
            UnitModel unit, UnitSources unitSources, UpstreamSnapshot upstream, boolean needBytecode
    ) {
        var unitNotes = new ArrayList<String>();
        var opts = JavacOptions.buildCompilerOptions(
                unit, unitSources.compileModuleInfo(), upstream.classDirs(), req.runCaches(), req.fullApMode(), unitNotes
        );
        try {
            return invokeJavac(unit, unitSources, upstream.indices(), needBytecode, opts, unitNotes);
        } catch (CompilationException ce) {
            if (opts.apFiltered() && !req.fullApMode()) {
                // Automatic zero-risk fallback: retry with full annotation processing enabled.
                var retryNotes = new ArrayList<String>();
                var fullOpts = JavacOptions.buildCompilerOptions(
                        unit, unitSources.compileModuleInfo(), upstream.classDirs(), req.runCaches(), true, retryNotes
                );
                return invokeJavac(unit, unitSources, upstream.indices(), needBytecode, fullOpts, retryNotes);
            }
            throw ce;
        }
    }

    private record ExtractedUnit(UnitFacts facts, Set<String> stringLiteralFqNames) {}

    private CompiledUnit invokeJavac(
            UnitModel unit,
            UnitSources unitSources,
            List<UnitIndex> upstreamIndices,
            boolean needBytecode,
            CompilerOptions opts,
            List<String> unitNotes
    ) {
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var pooled = opts.canPoolFileManager();
        var stdFm = acquireFileManager(unit, opts, diagnostics, pooled);
        var effectiveUpstream = unitSources.compileModuleInfo() ? List.<UnitIndex>of() : upstreamIndices;

        try (var fm = new InMemoryFileManager(stdFm, effectiveUpstream, !pooled)) {
            var compilationUnits = new ArrayList<JavaFileObject>(unitSources.compile().size());
            for (var se : unitSources.compile()) {
                compilationUnits.add(se.fileObject());
            }
            var task = (JavacTask) req.compiler().getTask(
                    java.io.Writer.nullWriter(), fm, diagnostics, opts.options(), null, compilationUnits
            );

            var analyzedCus = new TreeMap<String, CompilationUnitTree>();
            if (req.extractFacts()) {
                task.addTaskListener(new TaskListener() {
                    @Override
                    public void finished(TaskEvent e) {
                        if (e.getKind() == TaskEvent.Kind.ANALYZE && e.getCompilationUnit() != null) {
                            var cu = e.getCompilationUnit();
                            if (cu.getSourceFile() != null) {
                                analyzedCus.put(cu.getSourceFile().toUri().toString(), cu);
                            }
                        }
                    }
                });
            }

            var parsed = task.parse();
            task.analyze();

            var errors = JavacOptions.collectErrors(req.rootDir(), diagnostics);
            if (!errors.isEmpty()) {
                throw new CompilationException(
                        "javac failed for unit " + unit.unitId() + " with " + errors.size() + " error(s)", errors
                );
            }

            // Extract AST facts BEFORE task.generate(), which closes javac's internal Context.
            var extracted = req.extractFacts()
                    ? extractUnitFacts(unit, unitSources, task, fm, parsed, analyzedCus)
                    : new ExtractedUnit(null, Set.of());

            Map<String, byte[]> bytecode = Map.of();
            if (needBytecode) {
                task.generate();
                errors = JavacOptions.collectErrors(req.rootDir(), diagnostics);
                if (!errors.isEmpty()) {
                    throw new CompilationException("javac code generation failed for unit " + unit.unitId(), errors);
                }
                bytecode = fm.compiledClasses();
            }
            return new CompiledUnit(extracted.facts(), bytecode, extracted.stringLiteralFqNames(), unitNotes);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to compile unit " + unit.unitId() + ": " + e.getMessage(), e);
        }
    }

    private StandardJavaFileManager acquireFileManager(
            UnitModel unit,
            CompilerOptions opts,
            DiagnosticCollector<JavaFileObject> diagnostics,
            boolean pooled
    ) {
        var encodingName = unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding();
        var charset = Charset.forName(encodingName);
        if (!pooled) {
            return req.compiler().getStandardFileManager(diagnostics, Locale.ROOT, charset);
        }
        var stdFm = fmPool.acquire(req.compiler(), new FmKey(opts.releaseFlag(), encodingName), charset);
        try {
            if (!opts.hasClasspath()) {
                stdFm.setLocation(StandardLocation.CLASS_PATH, List.of());
            }
            if (!opts.hasProcessorPath()) {
                stdFm.setLocation(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            }
            return stdFm;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to reset pooled file manager for " + unit.unitId(), e);
        }
    }

    private ExtractedUnit extractUnitFacts(
            UnitModel unit,
            UnitSources unitSources,
            JavacTask task,
            InMemoryFileManager fm,
            Iterable<? extends CompilationUnitTree> parsed,
            Map<String, CompilationUnitTree> analyzedCus
    ) {
        var byUri = new TreeMap<String, SourceEntry>();
        for (var se : unitSources.all()) {
            byUri.put(se.fileObject().toUri().toString(), se);
        }

        // Start with final-round attributed CUs (which include annotation-processor generated files
        // such as MapStruct *MapperImpl), then retain any parsed CUs that emitted no ANALYZE event
        // (e.g., empty files or package-info.java).
        var allCus = new TreeMap<String, CompilationUnitTree>(analyzedCus);
        for (var cu : parsed) {
            if (cu.getSourceFile() != null) {
                allCus.putIfAbsent(cu.getSourceFile().toUri().toString(), cu);
            }
        }

        var trees = Trees.instance(task);
        var elements = task.getElements();
        var originCache = new HashMap<TypeElement, String>();
        var normJpmsScratch = jpmsScratch != null ? jpmsScratch.toAbsolutePath().normalize() : null;
        var hasModuleInfo = unitSources.compileModuleInfo();
        Function<TypeElement, String> externalOriginResolver = te -> resolveExternalTypeOrigin(
                te, trees, elements, fm, hasModuleInfo, normJpmsScratch, originCache
        );
        var extractor = new AstExtractor(
                trees, elements, task.getTypes(), req.semanticModels(), externalOriginResolver
        );
        var collector = new AstExtractor.Collector();
        if (!unitSources.compileModuleInfo() && !unitSources.moduleInfos().isEmpty()) {
            JavacOptions.parseDeferredModuleInfo(unitSources.moduleInfos(), collector);
        }

        for (var entry : allCus.entrySet()) {
            var cu = entry.getValue();
            var se = byUri.get(entry.getKey());
            if (se != null) {
                extractor.extractFile(cu, se.relPath(), se.content(), unit.isTest(), se.generated(), collector);
            } else {
                var genContent = readCharContentSafe(cu.getSourceFile());
                extractor.extractFile(
                        cu, generatedRelPath(cu.getSourceFile()), genContent, unit.isTest(), true, collector
                );
            }
        }

        collector.files.sort(Comparator.comparing(Facts.FileFact::path));
        collector.declarations.sort(Comparator.comparing(Facts.DeclFact::key).thenComparing(Facts.DeclFact::pos));
        collector.classStructures.sort(Comparator.comparing(Facts.ClassStructureFact::classKey));

        var traits = JavacOptions.detectTraits(unit, req.runCaches());
        var uf = new UnitFacts(
                unit.unitId(), unit.projectPath(), unit.sourceSet(), unit.isTest(), unit.isLibrary(),
                unit.dependencies(), unit.externalArtifacts(), traits.classpathJarNames(),
                traits.hasLombok(), traits.effectiveLanguageLevel(),
                collector.hasModuleInfo, collector.jpmsExportedPackages, collector.jpmsServiceProviders,
                collector.files, collector.declarations, collector.references, collector.calls,
                collector.catches, collector.blockingCalls, collector.timeCalls, collector.packageDeps,
                collector.throwSites, collector.messageMatches,
                collector.classStructures
        );
        return new ExtractedUnit(uf, collector.stringLiteralFqNames);
    }

    private static String resolveExternalTypeOrigin(
            TypeElement te,
            Trees trees,
            Elements elements,
            InMemoryFileManager fm,
            boolean hasModuleInfo,
            Path jpmsScratch,
            Map<TypeElement, String> cache
    ) {
        var cached = cache.get(te);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String origin = null;
        if (trees.getPath(te) == null) {
            var mod = elements.getModuleOf(te);
            var modName = mod != null && !mod.isUnnamed() ? mod.getQualifiedName().toString() : "";
            var isJdkModule = !modName.isEmpty()
                    && (!hasModuleInfo || modName.startsWith("java.") || modName.startsWith("jdk."));
            if (!isJdkModule) {
                var binaryName = elements.getBinaryName(te);
                if (binaryName != null && !binaryName.isEmpty()) {
                    origin = fm.resolveExternalClassOrigin(binaryName.toString(), modName, hasModuleInfo, jpmsScratch);
                }
            }
        }
        cache.put(te, origin == null ? "" : origin);
        return origin;
    }

    private static int resolveWorkerCount(int unitCount) {
        if (unitCount <= 1) return 1;
        String env = System.getenv("JAKIRI_JOBS");
        if (env != null && !env.isBlank()) {
            try {
                int parsed = Integer.parseInt(env.trim());
                if (parsed > 0) return Math.min(parsed, unitCount);
            } catch (NumberFormatException ignored) {
            }
        }
        int defaultWorkers = Math.min(Math.max(2, Runtime.getRuntime().availableProcessors() / 2), 6);
        return Math.min(defaultWorkers, unitCount);
    }

    private static Map<String, Set<String>> buildDirectDeps(List<UnitModel> units, Map<String, UnitModel> byId) {
        var deps = new TreeMap<String, Set<String>>();
        for (var u : units) {
            var d = new TreeSet<String>();
            for (var dep : u.dependencies()) {
                if (byId.containsKey(dep) && !dep.equals(u.unitId())) d.add(dep);
            }
            if (!u.sourceSet().equals("main")) {
                var ownMain = u.projectPath() + "/main";
                if (byId.containsKey(ownMain) && !ownMain.equals(u.unitId())) d.add(ownMain);
            }
            deps.put(u.unitId(), d);
        }
        return deps;
    }

    private static Map<String, Set<String>> buildReverseDeps(Set<String> allIds, Map<String, Set<String>> directDeps) {
        var rev = new TreeMap<String, Set<String>>();
        for (String id : allIds) rev.put(id, new TreeSet<>());
        for (var e : directDeps.entrySet()) {
            for (String dep : e.getValue()) {
                rev.computeIfAbsent(dep, k -> new TreeSet<>()).add(e.getKey());
            }
        }
        return rev;
    }

    private static Set<String> transitiveDependencyIds(String unitId, Map<String, Set<String>> directDeps) {
        var needed = new TreeSet<String>();
        var queue = new ArrayList<>(directDeps.getOrDefault(unitId, Set.of()));
        while (!queue.isEmpty()) {
            var dep = queue.remove(queue.size() - 1);
            if (needed.add(dep)) {
                queue.addAll(directDeps.getOrDefault(dep, Set.of()));
            }
        }
        return needed;
    }

    private static TopoResult topologicalOrderKahn(
            Map<String, UnitModel> byId,
            Map<String, Set<String>> directDeps,
            Map<String, Set<String>> reverseDeps
    ) {
        var inDegree = new TreeMap<String, Integer>();
        var ready = new PriorityQueue<String>();
        for (String id : byId.keySet()) {
            int deg = directDeps.getOrDefault(id, Set.of()).size();
            inDegree.put(id, deg);
            if (deg == 0) ready.add(id);
        }

        var result = new ArrayList<UnitModel>(byId.size());
        var emitted = new TreeSet<String>();
        while (!ready.isEmpty()) {
            String id = ready.poll();
            emitted.add(id);
            result.add(byId.get(id));
            for (String depOf : reverseDeps.getOrDefault(id, Set.of())) {
                int rem = inDegree.get(depOf) - 1;
                inDegree.put(depOf, rem);
                if (rem == 0) ready.add(depOf);
            }
        }

        boolean hasCycle = result.size() < byId.size();
        if (hasCycle) {
            // Break cycles deterministically by lexicographically smallest unitId (matching stock behavior).
            while (result.size() < byId.size()) {
                String next = null;
                for (String id : byId.keySet()) {
                    if (!emitted.contains(id) && emitted.containsAll(directDeps.get(id))) {
                        next = id;
                        break;
                    }
                }
                if (next == null) {
                    for (String id : byId.keySet()) {
                        if (!emitted.contains(id)) {
                            next = id;
                            break;
                        }
                    }
                }
                emitted.add(next);
                result.add(byId.get(next));
            }
        }
        return new TopoResult(result, hasCycle);
    }

    private static String generatedRelPath(JavaFileObject jfo) {
        var name = jfo.getName().replace('\\', '/');
        var marker = "/jakiri-mem/generated/";
        var idx = name.indexOf(marker);
        if (idx >= 0) {
            return "generated/" + name.substring(idx + marker.length());
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name.startsWith("generated/") ? name : "generated/" + name;
    }

    private static String readCharContentSafe(JavaFileObject jfo) {
        try {
            CharSequence cs = jfo.getCharContent(true);
            if (cs == null) {
                return "";
            }
            var content = cs.toString();
            if (content.indexOf('\r') >= 0 && content.contains("\r\n")) {
                content = content.replace("\r\n", "\n");
            }
            return content;
        } catch (IOException ignored) {
            return "";
        }
    }
}
