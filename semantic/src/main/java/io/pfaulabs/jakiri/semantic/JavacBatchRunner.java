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
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.UnitCache.CachedUnit;
import io.pfaulabs.jakiri.semantic.UnitCache.SourceInput;
import io.pfaulabs.jakiri.semantic.UnitGraph.PartialUnitPlan;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.Overlay;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.SourceEntry;
import io.pfaulabs.jakiri.semantic.hash.AbiHasher;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.Charset;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Function;
import javax.lang.model.element.TypeElement;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

/// Bounded-parallel DAG compiler executing [JavacTask] across a [UnitGraph.Subgraph]
/// with in-memory bytecode handoff and async disk cache writes.
final class JavacBatchRunner {
    private static final int CACHE_WRITER_QUEUE_CAPACITY = 32;

    enum ExecutionMode {
        EXTRACT(true, false, false),
        EXTRACT_BASELINE(true, true, true),
        DIAGNOSE(false, false, false),
        DIAGNOSE_COMMIT(true, true, false);

        private final boolean extractFacts;
        private final boolean retainNonLeafIndices;
        private final boolean retainSources;

        ExecutionMode(boolean extractFacts, boolean retainNonLeafIndices, boolean retainSources) {
            this.extractFacts = extractFacts;
            this.retainNonLeafIndices = retainNonLeafIndices;
            this.retainSources = retainSources;
        }

        boolean extractFacts() {
            return extractFacts;
        }

        boolean retainNonLeafIndices() {
            return retainNonLeafIndices;
        }

        boolean retainSources() {
            return retainSources;
        }
    }

    record ExecutionEnv(
            JavaCompiler compiler,
            Path normRootDir,
            RunCaches runCaches,
            boolean fullApMode,
            SemanticModels semanticModels,
            String semanticModelsFingerprint,
            @Nullable UnitCache unitCache) {
        ExecutionEnv withoutCache() {
            return unitCache == null
                    ? this
                    : new ExecutionEnv(
                            compiler,
                            normRootDir,
                            runCaches,
                            fullApMode,
                            semanticModels,
                            semanticModelsFingerprint,
                            null);
        }
    }

    record Baseline(
            Map<String, UnitIndex> indices, @Nullable Map<String, List<SourceEntry>> sources) {
        static final Baseline EMPTY = new Baseline(Map.of(), null);
    }

    record BatchResult(
            Map<String, UnitFacts> unitFacts,
            Map<String, Map<String, Set<String>>> stringLiteralsByFile,
            Map<String, List<String>> notes,
            Map<String, UnitIndex> indices,
            Map<String, List<SourceEntry>> sources) {}

    record BatchOutcome(
            BatchResult result,
            Set<String> completedUnitIds,
            @Nullable Throwable failure) {}

    record SubgraphRequest(
            ExecutionEnv env,
            UnitGraph graph,
            UnitGraph.Subgraph target,
            Baseline baseline,
            Overlay overlay,
            ExecutionMode mode,
            Map<String, PartialUnitPlan> partialPlans) {
        SubgraphRequest(
                ExecutionEnv env,
                UnitGraph graph,
                UnitGraph.Subgraph target,
                Baseline baseline,
                Overlay overlay,
                ExecutionMode mode) {
            this(env, graph, target, baseline, overlay, mode, Map.of());
        }
    }

    private sealed interface UnitOutcome permits CompiledOutcome, FailedOutcome {}

    private record FailedOutcome(String unitId, Throwable failure) implements UnitOutcome {}

    @Builder
    private record CompiledOutcome(
            String unitId,
            @Nullable UnitFacts facts,
            UnitIndex index,
            @Nullable Path classDir,
            String abiHash,
            Map<String, Set<String>> stringLiteralsByFile,
            List<String> notes,
            List<SourceEntry> sources)
            implements UnitOutcome {
        // Lombok @Builder passes null for unset record components
        @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
        private CompiledOutcome {
            if (index == null) index = UnitIndex.EMPTY;
            if (abiHash == null) abiHash = "";
            if (stringLiteralsByFile == null) stringLiteralsByFile = Map.of();
            if (notes == null) notes = List.of();
            if (sources == null) sources = List.of();
        }
    }

    private record UpstreamSnapshot(
            List<UnitIndex> indices, List<JpmsScratch.UpstreamClassDir> classDirs, Map<String, String> abiHashes) {}

    private record UnitSources(
            List<SourceEntry> all,
            List<SourceEntry> compile,
            List<SourceEntry> moduleInfos,
            boolean compileModuleInfo) {}

    private record CompiledUnit(
            @Nullable UnitFacts facts,
            Map<String, byte[]> bytecode,
            Map<String, Set<String>> stringLiteralsByFile,
            List<String> notes) {}

    private record ExtractedUnit(@Nullable UnitFacts facts, Map<String, Set<String>> stringLiteralsByFile) {}

    // Immutable per-run configuration (safe to read from worker threads).
    private final SubgraphRequest req;
    private final @Nullable JpmsScratch jpmsScratch;
    private final InMemoryFileManager.Pool fmPool;
    private final @Nullable ExecutorService cacheWriter;

    // Coordinator-thread-only accumulated state.
    private final Set<String> completedUnitIds = new TreeSet<>();
    private final Map<String, UnitFacts> unitFacts = new TreeMap<>();
    private final Map<String, Map<String, Set<String>>> stringLiteralsByFile = new TreeMap<>();
    private final Map<String, List<String>> unitNotes = new TreeMap<>();
    private final Map<String, UnitIndex> unitIndices = new TreeMap<>();
    private final Map<String, Path> unitClassDirs = new TreeMap<>();
    private final Map<String, String> unitAbiHashes = new TreeMap<>();
    private final Map<String, List<SourceEntry>> retainedSources = new TreeMap<>();
    private final Map<String, Integer> remainingTransDependents = new TreeMap<>();

    private JavacBatchRunner(
            SubgraphRequest req,
            @Nullable JpmsScratch jpmsScratch,
            InMemoryFileManager.Pool fmPool,
            @Nullable ExecutorService cacheWriter) {
        this.req = req;
        this.jpmsScratch = jpmsScratch;
        this.fmPool = fmPool;
        this.cacheWriter = cacheWriter;
        if (!req.mode().retainNonLeafIndices()) {
            for (var u : req.target().ordered()) {
                remainingTransDependents.put(u.unitId(), 0);
            }
            for (var u : req.target().ordered()) {
                for (var dep : req.graph().transDeps().getOrDefault(u.unitId(), Set.of())) {
                    var cur = remainingTransDependents.get(dep);
                    if (cur != null) {
                        remainingTransDependents.put(dep, cur + 1);
                    }
                }
            }
        }
    }

    static BatchResult executeSubgraph(SubgraphRequest req) {
        var outcome = executeSubgraphOutcome(req);
        if (outcome.failure() != null) {
            JavacOptions.rethrowFailure(outcome.failure());
        }
        return outcome.result();
    }

    static BatchOutcome executeSubgraphOutcome(SubgraphRequest req) {
        var failuresByUnit = new TreeMap<String, Throwable>();
        var workers = (req.graph().hasCycle() || isSequentialChain(req.target()))
                ? 1
                : JavacOptions.resolveWorkerCount(req.target().ordered().size());
        var cacheWriter = (req.env().unitCache() != null && req.mode().extractFacts())
                ? JavacOptions.createCacheWriter(CACHE_WRITER_QUEUE_CAPACITY)
                : null;

        JavacBatchRunner runner;
        try {
            runner = JavacOptions.withStdoutRedirected(() -> {
                try (var jpmsScratch = JpmsScratch.createIfNeeded(
                                req.target().ordered(),
                                req.overlay(),
                                req.baseline().sources());
                        var fmPool = new InMemoryFileManager.Pool()) {
                    var r = new JavacBatchRunner(req, jpmsScratch, fmPool, cacheWriter);
                    if (workers <= 1) {
                        r.runSerial(failuresByUnit);
                    } else {
                        r.runParallel(workers, failuresByUnit);
                    }
                    return r;
                }
            });
        } finally {
            if (cacheWriter != null) {
                JavacOptions.drainCacheWriter(cacheWriter);
            }
        }

        Throwable firstFailure = null;
        if (!failuresByUnit.isEmpty()) {
            for (var u : req.target().ordered()) {
                var failure = failuresByUnit.get(u.unitId());
                if (failure != null) {
                    firstFailure = failure;
                    break;
                }
            }
        }
        var result = new BatchResult(
                runner.unitFacts,
                runner.stringLiteralsByFile,
                runner.unitNotes,
                runner.unitIndices,
                runner.retainedSources);
        return new BatchOutcome(result, runner.completedUnitIds, firstFailure);
    }

    private static boolean isSequentialChain(UnitGraph.Subgraph target) {
        var ordered = target.ordered();
        for (var i = 1; i < ordered.size(); i++) {
            var deps = target.directDeps().getOrDefault(ordered.get(i).unitId(), Set.of());
            if (!deps.contains(ordered.get(i - 1).unitId())) {
                return false;
            }
        }
        return true;
    }

    private void runSerial(Map<String, Throwable> failuresByUnit) {
        for (var unit : req.target().ordered()) {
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
        var orderIndex =
                HashMap.<String, Integer>newHashMap(req.target().ordered().size());
        var inDegree = new TreeMap<String, Integer>();
        var ready = new PriorityQueue<String>();
        var ordered = req.target().ordered();
        for (var i = 0; i < ordered.size(); i++) {
            var id = ordered.get(i).unitId();
            orderIndex.put(id, i);
            var deg = req.target().directDeps().getOrDefault(id, Set.of()).size();
            inDegree.put(id, deg);
            if (deg == 0) {
                ready.add(id);
            }
        }

        var completed = new LinkedBlockingQueue<UnitOutcome>();
        var inFlight = 0;
        var earliestFailedOrder = Integer.MAX_VALUE;
        var executor = Executors.newFixedThreadPool(workers, r -> {
            var t = new Thread(r, "jakiri-javac-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            while (!ready.isEmpty() || inFlight > 0) {
                while (!ready.isEmpty()) {
                    var nextId = ready.remove();
                    if (orderIndex.getOrDefault(nextId, Integer.MAX_VALUE) >= earliestFailedOrder) {
                        continue;
                    }
                    submitUnit(nextId, executor, completed);
                    inFlight++;
                }
                if (inFlight == 0) {
                    break;
                }
                var outcome = completed.take();
                inFlight--;
                earliestFailedOrder = handleParallelCompletion(
                        outcome, orderIndex, earliestFailedOrder, inDegree, ready, failuresByUnit);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during javac extraction", ie);
        } finally {
            JavacOptions.shutdownExecutor(executor);
        }
    }

    private void submitUnit(String unitId, ExecutorService executor, LinkedBlockingQueue<UnitOutcome> completed) {
        var unit = req.graph().byId().get(unitId);
        if (unit == null) {
            throw new IllegalStateException("Unknown unit: " + unitId);
        }
        var needBytecode = needsBytecode(unitId);
        var upstream = buildUpstreamSnapshot(unitId);
        executor.execute(() -> {
            try {
                completed.put(compileOneUnit(unit, upstream, needBytecode));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                try {
                    completed.put(new FailedOutcome(unitId, t));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        });
    }

    private int handleParallelCompletion(
            UnitOutcome outcome,
            Map<String, Integer> orderIndex,
            int earliestFailedOrder,
            Map<String, Integer> inDegree,
            PriorityQueue<String> ready,
            Map<String, Throwable> failuresByUnit) {
        if (outcome instanceof FailedOutcome failed) {
            failuresByUnit.put(failed.unitId(), failed.failure());
            return Math.min(earliestFailedOrder, orderIndex.getOrDefault(failed.unitId(), Integer.MAX_VALUE));
        }
        var compiled = (CompiledOutcome) outcome;
        var doneId = compiled.unitId();
        recordOutcome(compiled, needsBytecode(doneId));
        for (var dependent : req.target().reverseDeps().getOrDefault(doneId, Set.of())) {
            var rem = inDegree.getOrDefault(dependent, 0) - 1;
            inDegree.put(dependent, rem);
            if (rem == 0 && orderIndex.getOrDefault(dependent, Integer.MAX_VALUE) < earliestFailedOrder) {
                ready.add(dependent);
            }
        }
        return earliestFailedOrder;
    }

    private boolean needsBytecode(String unitId) {
        return !req.target().reverseDeps().getOrDefault(unitId, Set.of()).isEmpty();
    }

    private UpstreamSnapshot buildUpstreamSnapshot(String unitId) {
        var depIds = req.graph().transDeps().getOrDefault(unitId, Set.of());
        if (depIds.isEmpty()) {
            return new UpstreamSnapshot(List.of(), List.of(), Map.of());
        }
        var indices = new ArrayList<UnitIndex>(depIds.size());
        var dirs = new ArrayList<JpmsScratch.UpstreamClassDir>();
        var abis = new TreeMap<String, String>();
        for (var depId : depIds) {
            var idx = unitIndices.get(depId);
            boolean fromBaseline = false;
            if (idx == null) {
                idx = req.baseline().indices().get(depId);
                fromBaseline = idx != null;
            }
            if (idx != null && !idx.isEmpty()) {
                indices.add(idx);
            }
            if (jpmsScratch != null) {
                var dir = ensureExplodedClassDir(jpmsScratch, depId, idx, fromBaseline);
                if (dir != null) {
                    dirs.add(new JpmsScratch.UpstreamClassDir(depId, dir));
                }
            }
            var abi = unitAbiHashes.get(depId);
            abis.put(depId, abi != null ? abi : "");
        }
        return new UpstreamSnapshot(List.copyOf(indices), List.copyOf(dirs), abis);
    }

    private @Nullable Path ensureExplodedClassDir(
            JpmsScratch scratch, String depId, @Nullable UnitIndex idx, boolean fromBaseline) {
        var dir = unitClassDirs.get(depId);
        if (dir == null && fromBaseline && idx != null && !idx.isEmpty()) {
            dir = scratch.writeExplodedClasses(depId, idx.rawClasses());
            unitClassDirs.put(depId, dir);
        }
        return dir;
    }

    private void recordOutcome(CompiledOutcome out, boolean needBytecode) {
        var id = out.unitId();
        completedUnitIds.add(id);
        if (out.facts() != null) unitFacts.put(id, out.facts());
        stringLiteralsByFile.put(id, out.stringLiteralsByFile());
        unitNotes.put(id, out.notes());
        if (needBytecode && !out.index().isEmpty()) unitIndices.put(id, out.index());
        if (out.classDir() != null) unitClassDirs.put(id, out.classDir());
        unitAbiHashes.put(id, out.abiHash());
        if (req.mode().retainSources()) retainedSources.put(id, out.sources());

        // Evict upstream bytecode as soon as its last transitive dependent completes.
        if (!req.mode().retainNonLeafIndices()) {
            for (var depId : req.graph().transDeps().getOrDefault(id, Set.of())) {
                var rem = remainingTransDependents.get(depId);
                if (rem != null) {
                    int next = rem - 1;
                    remainingTransDependents.put(depId, next);
                    if (next == 0) unitIndices.remove(depId);
                }
            }
        }
    }

    private CompiledOutcome compileOneUnit(UnitModel unit, UpstreamSnapshot upstream, boolean needBytecode) {
        var baseSources = req.baseline().sources();
        var sources = baseSources != null
                ? UnitSourceLoader.applyOverlayToBaseline(
                        req.env().normRootDir(),
                        unit,
                        baseSources.getOrDefault(unit.unitId(), List.of()),
                        req.overlay())
                : UnitSourceLoader.collectUnitSources(req.env().normRootDir(), unit, req.overlay());

        if (sources.isEmpty()) {
            return emptyOutcome(unit, sources);
        }
        var unitSources = partitionSources(unit, sources);
        if (unitSources.compile().isEmpty()) {
            return emptyOutcome(unit, sources);
        }

        var plan = req.partialPlans().get(unit.unitId());
        if (plan != null) {
            return compilePartialUnit(unit, unitSources, upstream, needBytecode, plan);
        }

        var unitCache = req.env().unitCache();
        var cacheKey =
                unitCache != null ? computeCacheKeyIfEnabled(unit, sources, upstream, needBytecode, unitCache) : null;
        if (unitCache != null && cacheKey != null) {
            var hit = unitCache.get(cacheKey);
            if (hit != null) {
                return buildUnitOutcome(
                        unit,
                        hit.facts(),
                        hit.bytecode(),
                        hit.abiHash(),
                        hit.stringLiteralsByFile(),
                        hit.notes(),
                        sources,
                        needBytecode);
            }
        }

        var compiled = compileWithJavac(
                unit, unitSources, upstream, needBytecode, req.mode().extractFacts());
        var bytecode = compiled.bytecode();
        var abiHash = (needBytecode && unitCache != null) ? AbiHasher.hash(bytecode) : "";

        if (unitCache != null && cacheKey != null && cacheWriter != null && compiled.facts() != null) {
            var entry = new CachedUnit(
                    compiled.facts(), compiled.stringLiteralsByFile(), compiled.notes(), abiHash, bytecode);
            cacheWriter.execute(() -> unitCache.put(cacheKey, entry));
        }
        return buildUnitOutcome(
                unit,
                compiled.facts(),
                bytecode,
                abiHash,
                compiled.stringLiteralsByFile(),
                compiled.notes(),
                sources,
                needBytecode);
    }

    private @Nullable String computeCacheKeyIfEnabled(
            UnitModel unit,
            List<SourceEntry> sources,
            UpstreamSnapshot upstream,
            boolean needBytecode,
            UnitCache unitCache) {
        if (!req.mode().extractFacts()) {
            return null;
        }
        var sourceInputs = new ArrayList<SourceInput>(sources.size());
        for (var s : sources) {
            sourceInputs.add(new SourceInput(s.relPath(), s.generated(), s.content()));
        }
        return unitCache.computeKey(
                unit,
                sourceInputs,
                needBytecode,
                req.env().fullApMode(),
                req.env().semanticModelsFingerprint(),
                upstream.abiHashes(),
                req.env().normRootDir(),
                req.env().runCaches());
    }

    private CompiledOutcome buildUnitOutcome(
            UnitModel unit,
            @Nullable UnitFacts facts,
            Map<String, byte[]> bytecode,
            String abiHash,
            Map<String, Set<String>> stringLiterals,
            List<String> notes,
            List<SourceEntry> sources,
            boolean needBytecode) {
        var idx = needBytecode ? UnitIndex.of(bytecode) : UnitIndex.EMPTY;
        var classDir = (jpmsScratch != null && needBytecode && !bytecode.isEmpty())
                ? jpmsScratch.writeExplodedClasses(unit.unitId(), bytecode)
                : null;
        return CompiledOutcome.builder()
                .unitId(unit.unitId())
                .facts(facts)
                .index(idx)
                .classDir(classDir)
                .abiHash(abiHash)
                .stringLiteralsByFile(stringLiterals)
                .notes(notes)
                .sources(req.mode().retainSources() ? sources : List.of())
                .build();
    }

    private CompiledOutcome emptyOutcome(UnitModel unit, List<SourceEntry> sources) {
        var emptyFacts = req.mode().extractFacts()
                ? JavacOptions.emptyUnitFacts(unit, req.env().runCaches())
                : null;
        return CompiledOutcome.builder()
                .unitId(unit.unitId())
                .facts(emptyFacts)
                .sources(req.mode().retainSources() ? sources : List.of())
                .build();
    }

    private static UnitSources partitionSources(UnitModel unit, List<SourceEntry> sources) {
        var effectiveRel = JavacOptions.effectiveRelease(unit);
        var moduleInfos = new ArrayList<SourceEntry>();
        for (var s : sources) {
            if (UnitSourceLoader.isModuleInfo(s.path())) {
                moduleInfos.add(s);
            }
        }
        boolean compileModuleInfo = !moduleInfos.isEmpty() && (effectiveRel == null || effectiveRel >= 9);
        if (compileModuleInfo || moduleInfos.isEmpty()) {
            return new UnitSources(sources, sources, moduleInfos, compileModuleInfo);
        }
        var compile = new ArrayList<SourceEntry>(sources.size() - moduleInfos.size());
        for (var s : sources) {
            if (!UnitSourceLoader.isModuleInfo(s.path())) {
                compile.add(s);
            }
        }
        return new UnitSources(sources, compile, moduleInfos, false);
    }

    private CompiledOutcome compilePartialUnit(
            UnitModel unit,
            UnitSources unitSources,
            UpstreamSnapshot upstream,
            boolean needBytecode,
            PartialUnitPlan plan) {
        var filteredCompile = new ArrayList<SourceEntry>(plan.compileRelPaths().size());
        if (!plan.compileRelPaths().isEmpty()) {
            for (var se : unitSources.compile()) {
                if (plan.compileRelPaths().contains(se.relPath())) {
                    filteredCompile.add(se);
                }
            }
        }
        if (filteredCompile.isEmpty()) {
            return CompiledOutcome.builder()
                    .unitId(unit.unitId())
                    .index(needBytecode ? plan.selfClasspathIndex() : UnitIndex.EMPTY)
                    .build();
        }
        var partialSources = new UnitSources(unitSources.all(), filteredCompile, unitSources.moduleInfos(), false);
        var indices = upstream.indices();
        if (!plan.selfClasspathIndex().isEmpty()) {
            var withSelf = new ArrayList<UnitIndex>(indices.size() + 1);
            withSelf.addAll(indices);
            withSelf.add(plan.selfClasspathIndex());
            indices = withSelf;
        }
        var partialUpstream = new UpstreamSnapshot(indices, upstream.classDirs(), upstream.abiHashes());
        var compiled = compileWithJavac(
                unit, partialSources, partialUpstream, needBytecode, req.mode().extractFacts());
        var mergedIdx = needBytecode ? plan.selfClasspathIndex().withAdditional(compiled.bytecode()) : UnitIndex.EMPTY;
        return CompiledOutcome.builder()
                .unitId(unit.unitId())
                .facts(compiled.facts())
                .index(mergedIdx)
                .stringLiteralsByFile(compiled.stringLiteralsByFile())
                .notes(compiled.notes())
                .build();
    }

    private CompiledUnit compileWithJavac(
            UnitModel unit,
            UnitSources unitSources,
            UpstreamSnapshot upstream,
            boolean needBytecode,
            boolean extractFacts) {
        var unitNotes = new ArrayList<String>();
        var unitModuleName =
                unitSources.compileModuleInfo() ? JpmsScratch.extractModuleName(unitSources.moduleInfos()) : null;
        var opts = JavacOptions.buildCompilerOptions(
                unit,
                unitSources.compileModuleInfo(),
                unitModuleName,
                upstream.classDirs(),
                req.env().runCaches(),
                req.env().fullApMode(),
                unitNotes);
        try {
            return invokeJavac(unit, unitSources, upstream.indices(), needBytecode, extractFacts, opts, unitNotes);
        } catch (CompilationException ce) {
            if (opts.apFiltered() && !req.env().fullApMode()) {
                var retryNotes = new ArrayList<String>();
                var fullOpts = JavacOptions.buildCompilerOptions(
                        unit,
                        unitSources.compileModuleInfo(),
                        unitModuleName,
                        upstream.classDirs(),
                        req.env().runCaches(),
                        true,
                        retryNotes);
                return invokeJavac(
                        unit, unitSources, upstream.indices(), needBytecode, extractFacts, fullOpts, retryNotes);
            }
            throw ce;
        }
    }

    private CompiledUnit invokeJavac(
            UnitModel unit,
            UnitSources unitSources,
            List<UnitIndex> upstreamIndices,
            boolean needBytecode,
            boolean extractFacts,
            CompilerOptions opts,
            List<String> unitNotes) {
        var diagnostics = new DiagnosticCollector<@Nullable JavaFileObject>();
        var pooled = opts.canPoolFileManager();
        var stdFm = acquireFileManager(unit, opts, diagnostics, pooled);
        var effectiveUpstream = unitSources.compileModuleInfo() ? List.<UnitIndex>of() : upstreamIndices;

        try (var fm = new InMemoryFileManager(stdFm, effectiveUpstream, !pooled)) {
            var compilationUnits =
                    new ArrayList<JavaFileObject>(unitSources.compile().size());
            for (var se : unitSources.compile()) {
                compilationUnits.add(se.fileObject());
            }
            var task = (JavacTask) req.env()
                    .compiler()
                    .getTask(Writer.nullWriter(), fm, diagnostics, opts.options(), null, compilationUnits);

            var analyzedCus = new TreeMap<String, CompilationUnitTree>();
            if (extractFacts) {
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

            var errors = JavacOptions.collectErrors(req.env().normRootDir(), diagnostics);
            if (!errors.isEmpty()) {
                throw new CompilationException(
                        "javac failed for unit " + unit.unitId() + " with " + errors.size() + " error(s)", errors);
            }

            // Extract AST facts BEFORE task.generate(), which closes javac's internal Context.
            var extracted = extractFacts
                    ? extractUnitFacts(unit, unitSources, task, fm, parsed, analyzedCus)
                    : new ExtractedUnit(null, Map.of());

            Map<String, byte[]> bytecode = Map.of();
            if (needBytecode) {
                task.generate();
                errors = JavacOptions.collectErrors(req.env().normRootDir(), diagnostics);
                if (!errors.isEmpty()) {
                    throw new CompilationException("javac code generation failed for unit " + unit.unitId(), errors);
                }
                bytecode = fm.compiledClasses();
            }
            return new CompiledUnit(extracted.facts(), bytecode, extracted.stringLiteralsByFile(), unitNotes);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to compile unit " + unit.unitId() + ": " + e.getMessage(), e);
        }
    }

    private StandardJavaFileManager acquireFileManager(
            UnitModel unit,
            CompilerOptions opts,
            DiagnosticCollector<@Nullable JavaFileObject> diagnostics,
            boolean pooled) {
        var encodingName = unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding();
        var charset = Charset.forName(encodingName);
        if (!pooled) {
            return req.env().compiler().getStandardFileManager(diagnostics, Locale.ROOT, charset);
        }
        var stdFm = fmPool.acquire(
                req.env().compiler(), new InMemoryFileManager.Pool.Key(opts.releaseFlag(), encodingName), charset);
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
            Map<String, CompilationUnitTree> analyzedCus) {
        var byUri = new TreeMap<String, SourceEntry>();
        for (var se : unitSources.all()) {
            byUri.put(se.fileObject().toUri().toString(), se);
        }

        // Start with final-round attributed CUs (including AP-generated files such as MapStruct *MapperImpl),
        // then retain any parsed CUs that emitted no ANALYZE event (e.g., empty files or package-info.java).
        var allCus = new TreeMap<String, CompilationUnitTree>(analyzedCus);
        for (var cu : parsed) {
            if (cu.getSourceFile() != null) {
                allCus.putIfAbsent(cu.getSourceFile().toUri().toString(), cu);
            }
        }

        var trees = Trees.instance(task);
        var elements = task.getElements();
        var originCache = new HashMap<TypeElement, String>();
        var scratchRoot = jpmsScratch != null ? jpmsScratch.rootDir() : null;
        var hasModuleInfo = unitSources.compileModuleInfo();
        Function<TypeElement, @Nullable String> externalOriginResolver = te -> JavacOptions.resolveExternalTypeOrigin(
                te, trees, elements, fm, hasModuleInfo, scratchRoot, originCache);
        var extractor =
                new AstExtractor(trees, elements, task.getTypes(), req.env().semanticModels(), externalOriginResolver);
        var symbols = new SymbolKeys(trees, elements, task.getTypes());
        var flow = new FlowExtractor(trees, symbols, elements, task.getTypes());
        var collector = new AstExtractor.Collector();
        if (!unitSources.compileModuleInfo() && !unitSources.moduleInfos().isEmpty()) {
            JpmsScratch.parseDeferredModuleInfo(unitSources.moduleInfos(), collector);
        }

        for (var entry : allCus.entrySet()) {
            var cu = entry.getValue();
            var se = byUri.get(entry.getKey());
            var path = se != null ? se.relPath() : InMemoryFileManager.generatedRelPath(cu.getSourceFile());
            if (se != null) {
                extractor.extractFile(cu, path, se.content(), unit.isTest(), se.generated(), collector);
            } else {
                var genContent = JavacOptions.readCharContentSafe(cu.getSourceFile());
                extractor.extractFile(cu, path, genContent, unit.isTest(), true, collector);
            }
            // Tests check the program, they are not a part of what it does.
            if (!unit.isTest()) {
                flow.extract(cu, path);
            }
        }

        collector.files.sort(Comparator.comparing(Facts.FileFact::path));
        collector.declarations.sort(Comparator.comparing(Facts.DeclFact::key).thenComparing(Facts.DeclFact::pos));
        collector.classStructures.sort(Comparator.comparing(Facts.ClassStructureFact::classKey));

        var traits = JavacOptions.detectTraits(unit, req.env().runCaches());
        var uf = UnitFacts.builder()
                .unitId(unit.unitId())
                .projectPath(unit.projectPath())
                .sourceSet(unit.sourceSet())
                .isTest(unit.isTest())
                .isLibrary(unit.isLibrary())
                .dependencies(unit.dependencies())
                .externalArtifacts(unit.externalArtifacts())
                .testSelections(unit.testSelections())
                .classpathJarNames(traits.classpathJarNames())
                .hasLombok(traits.hasLombok())
                .effectiveLanguageLevel(traits.effectiveLanguageLevel())
                .hasModuleInfo(collector.hasModuleInfo)
                .jpmsExportedPackages(collector.jpmsExportedPackages)
                .jpmsServiceProviders(collector.jpmsServiceProviders)
                .files(collector.files)
                .declarations(collector.declarations)
                .references(collector.references)
                .calls(collector.calls)
                .catches(collector.catches)
                .blockingCalls(collector.blockingCalls)
                .timeCalls(collector.timeCalls)
                .packageDeps(collector.packageDeps)
                .throwSites(collector.throwSites)
                .messageMatches(collector.messageMatches)
                .classStructures(collector.classStructures)
                .flow(flow.unit())
                .build();
        return new ExtractedUnit(uf, collector.stringLiteralsByFile);
    }
}
