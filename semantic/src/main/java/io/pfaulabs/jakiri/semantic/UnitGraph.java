package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.InMemoryFileManager.UnitIndex;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.SourceEntry;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic dependency DAG over {@link UnitModel}s with Kahn topological ordering and
 * affected-subgraph slicing for incremental recompilation.
 */
record UnitGraph(
        Map<String, UnitModel> byId,
        Map<String, Set<String>> directDeps,
        Map<String, Set<String>> reverseDeps,
        Map<String, Set<String>> transDeps,
        List<UnitModel> ordered,
        boolean hasCycle) {
    record Subgraph(
            List<UnitModel> ordered, Map<String, Set<String>> directDeps, Map<String, Set<String>> reverseDeps) {}

    private record TopoResult(List<UnitModel> ordered, boolean hasCycle) {}

    static UnitGraph of(List<UnitModel> units) {
        var byId = new TreeMap<String, UnitModel>();
        for (var u : units) {
            byId.put(u.unitId(), u);
        }
        var directDeps = buildDirectDeps(units, byId);
        var reverseDeps = buildReverseDeps(byId.keySet(), directDeps);
        var transDeps = new TreeMap<String, Set<String>>();
        for (var id : byId.keySet()) {
            transDeps.put(id, transitiveDependencyIds(id, directDeps));
        }
        var topo = topologicalOrderKahn(byId, directDeps, reverseDeps);
        return new UnitGraph(byId, directDeps, reverseDeps, transDeps, topo.ordered(), topo.hasCycle());
    }

    Subgraph fullSubgraph() {
        return new Subgraph(ordered, directDeps, reverseDeps);
    }

    Set<String> affectedClosure(Set<String> seeds) {
        var closure = new TreeSet<String>();
        var queue = new ArrayDeque<>(seeds);
        while (!queue.isEmpty()) {
            var id = queue.poll();
            if (!closure.add(id)) {
                continue;
            }
            for (var dependent : reverseDeps.getOrDefault(id, Set.of())) {
                if (!closure.contains(dependent)) {
                    queue.add(dependent);
                }
            }
        }
        return closure;
    }

    Subgraph subgraph(Set<String> affected) {
        var affectedOrdered = new ArrayList<UnitModel>(affected.size());
        var subDirect = new TreeMap<String, Set<String>>();
        var subReverse = new TreeMap<String, Set<String>>();
        for (var u : ordered) {
            var id = u.unitId();
            if (!affected.contains(id)) {
                continue;
            }
            affectedOrdered.add(u);
            subDirect.put(id, filterSet(directDeps.getOrDefault(id, Set.of()), affected));
            subReverse.put(id, filterSet(reverseDeps.getOrDefault(id, Set.of()), affected));
        }
        return new Subgraph(affectedOrdered, subDirect, subReverse);
    }

    private static Set<String> filterSet(Set<String> items, Set<String> allowed) {
        var out = new TreeSet<String>();
        for (var item : items) {
            if (allowed.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    private static Map<String, Set<String>> buildDirectDeps(List<UnitModel> units, Map<String, UnitModel> byId) {
        var deps = new TreeMap<String, Set<String>>();
        for (var u : units) {
            var d = new TreeSet<String>();
            for (var dep : u.dependencies()) {
                if (byId.containsKey(dep) && !dep.equals(u.unitId())) {
                    d.add(dep);
                }
            }
            if (!u.sourceSet().equals("main")) {
                var ownMain = u.projectPath() + "/main";
                if (byId.containsKey(ownMain) && !ownMain.equals(u.unitId())) {
                    d.add(ownMain);
                }
            }
            deps.put(u.unitId(), d);
        }
        return deps;
    }

    private static Map<String, Set<String>> buildReverseDeps(Set<String> allIds, Map<String, Set<String>> directDeps) {
        var rev = new TreeMap<String, Set<String>>();
        for (var id : allIds) {
            rev.put(id, new TreeSet<>());
        }
        for (var e : directDeps.entrySet()) {
            for (var dep : e.getValue()) {
                rev.computeIfAbsent(dep, k -> new TreeSet<>()).add(e.getKey());
            }
        }
        return rev;
    }

    private static Set<String> transitiveDependencyIds(String unitId, Map<String, Set<String>> directDeps) {
        var needed = new TreeSet<String>();
        var stack = new ArrayDeque<>(directDeps.getOrDefault(unitId, Set.of()));
        while (!stack.isEmpty()) {
            var dep = stack.pop();
            if (needed.add(dep)) {
                for (var next : directDeps.getOrDefault(dep, Set.of())) {
                    if (!needed.contains(next)) {
                        stack.push(next);
                    }
                }
            }
        }
        return needed;
    }

    private static TopoResult topologicalOrderKahn(
            Map<String, UnitModel> byId, Map<String, Set<String>> directDeps, Map<String, Set<String>> reverseDeps) {
        var inDegree = new TreeMap<String, Integer>();
        var ready = new PriorityQueue<String>();
        for (var id : byId.keySet()) {
            int deg = directDeps.getOrDefault(id, Set.of()).size();
            inDegree.put(id, deg);
            if (deg == 0) {
                ready.add(id);
            }
        }

        var result = new ArrayList<UnitModel>(byId.size());
        var emitted = new TreeSet<String>();
        drainReady(byId, reverseDeps, inDegree, ready, emitted, result);

        boolean hasCycle = result.size() < byId.size();
        if (hasCycle) {
            // Deterministically break cycles by emitting the lexicographically smallest remaining node,
            // then draining any nodes whose remaining in-degree drops to zero.
            while (result.size() < byId.size()) {
                var next = firstUnemitted(byId.keySet(), emitted);
                emitNode(next, byId, reverseDeps, inDegree, ready, emitted, result);
                drainReady(byId, reverseDeps, inDegree, ready, emitted, result);
            }
        }
        return new TopoResult(List.copyOf(result), hasCycle);
    }

    private static void drainReady(
            Map<String, UnitModel> byId,
            Map<String, Set<String>> reverseDeps,
            Map<String, Integer> inDegree,
            PriorityQueue<String> ready,
            Set<String> emitted,
            List<UnitModel> result) {
        while (!ready.isEmpty()) {
            var id = ready.poll();
            if (!emitted.contains(id)) {
                emitNode(id, byId, reverseDeps, inDegree, ready, emitted, result);
            }
        }
    }

    private static void emitNode(
            String id,
            Map<String, UnitModel> byId,
            Map<String, Set<String>> reverseDeps,
            Map<String, Integer> inDegree,
            PriorityQueue<String> ready,
            Set<String> emitted,
            List<UnitModel> result) {
        emitted.add(id);
        var unit = byId.get(id);
        if (unit != null) {
            result.add(unit);
        }
        for (var depOf : reverseDeps.getOrDefault(id, Set.of())) {
            if (!emitted.contains(depOf)) {
                int rem = inDegree.getOrDefault(depOf, 0) - 1;
                inDegree.put(depOf, rem);
                if (rem == 0) {
                    ready.add(depOf);
                }
            }
        }
    }

    private static String firstUnemitted(Set<String> allIds, Set<String> emitted) {
        for (var id : allIds) {
            if (!emitted.contains(id)) {
                return id;
            }
        }
        throw new IllegalStateException("Expected unemitted unit in cycle");
    }

    /**
     * File-level incremental compilation plan for a single unit during {@code DIAGNOSE}.
     * When {@link #compileRelPaths()} is empty, the unit needs no {@code javac} invocation at all.
     */
    record PartialUnitPlan(Set<String> compileRelPaths, Set<String> deletedRelPaths, UnitIndex selfClasspathIndex) {}

    record UpstreamDelta(Set<String> changedTypes, Set<String> deletedPkgs, boolean opaque) {
        static final UpstreamDelta EMPTY = new UpstreamDelta(Set.of(), Set.of(), false);

        boolean isEmpty() {
            return !opaque && changedTypes.isEmpty() && deletedPkgs.isEmpty();
        }

        UpstreamDelta merge(UpstreamDelta other) {
            if (other.isEmpty()) return this;
            if (this.isEmpty()) return other;
            var types = new TreeSet<>(changedTypes);
            types.addAll(other.changedTypes);
            var pkgs = new TreeSet<>(deletedPkgs);
            pkgs.addAll(other.deletedPkgs);
            return new UpstreamDelta(types, pkgs, opaque || other.opaque);
        }
    }

    record PlanResult(Map<String, PartialUnitPlan> partialPlans, Map<String, UpstreamDelta> exportedDeltas) {}

    /**
     * Intra-unit and cross-unit file dependency index built once from baseline {@link UnitFacts}
     * and source entries so {@link JavacExtractor.Session} can verify small edit deltas by
     * recompiling only changed files and their affected dependents.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    static final class FileDepIndex {
        private record UnitFileGraph(
                int totalFiles,
                boolean hasModuleInfo,
                Set<String> generatedTypes,
                Set<String> generatedTriggerFiles,
                Map<Path, String> relPathByAbsPath,
                Map<String, String> packageByFile,
                Map<String, Set<String>> topLevelTypesByFile,
                Map<String, Set<String>> allTypesByFile,
                Map<String, Set<String>> forwardDeps,
                Map<String, Set<String>> reverseDeps,
                Map<String, Set<String>> directSubtypes,
                Map<String, Set<String>> wildcardPkgConsumers) {}

        private final Map<String, UnitFileGraph> units;
        private final Map<String, Map<String, Set<String>>> crossUnitConsumers;
        private final Map<String, Map<String, Set<String>>> crossUnitWildcardConsumers;

        static FileDepIndex build(
                Map<String, UnitFacts> baselineFacts, Map<String, List<SourceEntry>> baselineSources) {
            var globalTypeOwnerUnit = new TreeMap<String, String>();
            var unitGraphs = new TreeMap<String, UnitFileGraph>();
            var rawRefsByUnit = new TreeMap<String, Map<String, Set<String>>>();
            var rawWildcardsByUnit = new TreeMap<String, Map<String, Set<String>>>();

            for (var e : baselineFacts.entrySet()) {
                var unitId = e.getKey();
                var uf = e.getValue();
                var sources = baselineSources.getOrDefault(unitId, List.of());
                var relPathByAbs = new TreeMap<Path, String>();
                for (var se : sources) {
                    relPathByAbs.put(se.path(), se.relPath());
                }

                var packageByFile = new TreeMap<String, String>();
                for (var ff : uf.files()) {
                    packageByFile.put(ff.path(), ff.packageName());
                }

                var topLevelTypes = new TreeMap<String, Set<String>>();
                var allTypes = new TreeMap<String, Set<String>>();
                var fileByType = new TreeMap<String, String>();
                var refsByFile = new TreeMap<String, Set<String>>();
                var superRefsByFile = new TreeMap<String, Set<String>>();
                var generatedTypes = new TreeSet<String>();
                var generatedRefs = new TreeSet<String>();
                for (var d : uf.declarations()) {
                    var file = d.pos().file();
                    if (file.startsWith("generated/")) {
                        if (isTypeDecl(d.kind())) {
                            generatedTypes.add(d.fqName());
                            globalTypeOwnerUnit.put(d.fqName(), unitId);
                            for (var st : d.supertypes()) addTypeName(generatedRefs, st);
                        }
                        if (d.returnType() != null)
                            addTypeName(generatedRefs, d.returnType().fqName());
                        if (d.fieldType() != null)
                            addTypeName(generatedRefs, d.fieldType().fqName());
                        for (var p : d.params())
                            addTypeName(generatedRefs, p.type().fqName());
                        for (var a : d.annotations()) addTypeName(generatedRefs, a.fqName());
                        continue;
                    }
                    if (isTypeDecl(d.kind())) {
                        allTypes.computeIfAbsent(file, k -> new TreeSet<>()).add(d.fqName());
                        fileByType.put(d.fqName(), file);
                        globalTypeOwnerUnit.put(d.fqName(), unitId);
                        if (d.ownerKey() == null) {
                            topLevelTypes
                                    .computeIfAbsent(file, k -> new TreeSet<>())
                                    .add(d.fqName());
                        }
                        for (var st : d.supertypes()) {
                            addRef(refsByFile, file, st);
                            addRef(superRefsByFile, file, st);
                        }
                    }
                    if (d.returnType() != null)
                        addRef(refsByFile, file, d.returnType().fqName());
                    if (d.fieldType() != null)
                        addRef(refsByFile, file, d.fieldType().fqName());
                    for (var p : d.params()) addRef(refsByFile, file, p.type().fqName());
                    for (var a : d.annotations()) addRef(refsByFile, file, a.fqName());
                }
                for (var r : uf.references()) {
                    var file = r.pos().file();
                    var isTypeRef = r.kind() == RefKind.TYPE
                            || r.kind() == RefKind.CLASS_LITERAL
                            || r.kind() == RefKind.ANNOTATION
                            || r.kind() == RefKind.ANONYMOUS_IMPL;
                    if (file.startsWith("generated/")) {
                        addTypeName(generatedRefs, r.targetOwnerFqName());
                        if (isTypeRef) addTypeName(generatedRefs, r.targetKey());
                        continue;
                    }
                    addRef(refsByFile, file, r.targetOwnerFqName());
                    if (isTypeRef) {
                        addRef(refsByFile, file, r.targetKey());
                    }
                }
                var wildcardsByPkg = new TreeMap<String, Set<String>>();
                for (var se : sources) {
                    scanImports(se.relPath(), se.content(), refsByFile, wildcardsByPkg);
                }
                var generatedTriggerFiles = new TreeSet<String>();
                if (!generatedTypes.isEmpty() || !generatedRefs.isEmpty()) {
                    for (var typeFq : generatedRefs) {
                        var known = resolveKnownType(typeFq, fileByType.keySet());
                        if (known != null) {
                            var srcFile = fileByType.get(known);
                            if (srcFile != null) generatedTriggerFiles.add(srcFile);
                        }
                    }
                    for (var re : refsByFile.entrySet()) {
                        for (var typeFq : re.getValue()) {
                            if (resolveKnownType(typeFq, generatedTypes) != null) {
                                generatedTriggerFiles.add(re.getKey());
                                break;
                            }
                        }
                    }
                }

                var forwardDeps = new TreeMap<String, Set<String>>();
                var reverseDeps = new TreeMap<String, Set<String>>();
                for (var re : refsByFile.entrySet()) {
                    var fromFile = re.getKey();
                    for (var typeFq : re.getValue()) {
                        var known = resolveKnownType(typeFq, fileByType.keySet());
                        var targetFile = known != null ? fileByType.get(known) : null;
                        if (targetFile != null && !targetFile.equals(fromFile)) {
                            forwardDeps
                                    .computeIfAbsent(fromFile, k -> new TreeSet<>())
                                    .add(targetFile);
                            reverseDeps
                                    .computeIfAbsent(targetFile, k -> new TreeSet<>())
                                    .add(fromFile);
                        }
                    }
                }
                var directSubtypes = new TreeMap<String, Set<String>>();
                for (var se : superRefsByFile.entrySet()) {
                    var subFile = se.getKey();
                    for (var superFq : se.getValue()) {
                        var known = resolveKnownType(superFq, fileByType.keySet());
                        var superFile = known != null ? fileByType.get(known) : null;
                        if (superFile != null && !superFile.equals(subFile)) {
                            directSubtypes
                                    .computeIfAbsent(superFile, k -> new TreeSet<>())
                                    .add(subFile);
                        }
                    }
                }

                unitGraphs.put(
                        unitId,
                        new UnitFileGraph(
                                sources.size(),
                                uf.hasModuleInfo(),
                                generatedTypes,
                                generatedTriggerFiles,
                                relPathByAbs,
                                packageByFile,
                                topLevelTypes,
                                allTypes,
                                forwardDeps,
                                reverseDeps,
                                directSubtypes,
                                wildcardsByPkg));
                rawRefsByUnit.put(unitId, refsByFile);
                rawWildcardsByUnit.put(unitId, wildcardsByPkg);
            }

            var crossUnitConsumers = new TreeMap<String, Map<String, Set<String>>>();
            for (var ue : rawRefsByUnit.entrySet()) {
                var consumerUnit = ue.getKey();
                for (var fe : ue.getValue().entrySet()) {
                    var consumerFile = fe.getKey();
                    for (var typeFq : fe.getValue()) {
                        var ownerType = resolveKnownType(typeFq, globalTypeOwnerUnit.keySet());
                        if (ownerType != null && !consumerUnit.equals(globalTypeOwnerUnit.get(ownerType))) {
                            crossUnitConsumers
                                    .computeIfAbsent(ownerType, k -> new TreeMap<>())
                                    .computeIfAbsent(consumerUnit, k -> new TreeSet<>())
                                    .add(consumerFile);
                        }
                    }
                }
            }
            var crossUnitWildcards = new TreeMap<String, Map<String, Set<String>>>();
            for (var ue : rawWildcardsByUnit.entrySet()) {
                var consumerUnit = ue.getKey();
                for (var pe : ue.getValue().entrySet()) {
                    crossUnitWildcards
                            .computeIfAbsent(pe.getKey(), k -> new TreeMap<>())
                            .computeIfAbsent(consumerUnit, k -> new TreeSet<>())
                            .addAll(pe.getValue());
                }
            }
            return new FileDepIndex(unitGraphs, crossUnitConsumers, crossUnitWildcards);
        }

        PlanResult plan(
                UnitGraph graph,
                Subgraph target,
                Map<String, Set<Path>> changedPathsByUnit,
                Map<String, UpstreamDelta> pendingUpstreamByUnit,
                Set<Path> deletedPaths,
                Map<String, List<Path>> normalizedSourceDirs,
                Map<String, UnitIndex> checkpointIndices) {
            var plans = new TreeMap<String, PartialUnitPlan>();
            var exportedDeltas = new TreeMap<String, UpstreamDelta>();

            for (var unit : target.ordered()) {
                var id = unit.unitId();
                var ug = units.get(id);
                if (ug == null) {
                    exportedDeltas.put(id, new UpstreamDelta(Set.of(), Set.of(), true));
                    continue;
                }

                var unitUpstream = pendingUpstreamByUnit.getOrDefault(id, UpstreamDelta.EMPTY);
                for (var depId : graph.transDeps().getOrDefault(id, Set.of())) {
                    var depDelta = exportedDeltas.get(depId);
                    if (depDelta != null) {
                        unitUpstream = unitUpstream.merge(depDelta);
                    }
                }

                var needBytecode =
                        !target.reverseDeps().getOrDefault(id, Set.of()).isEmpty();
                var unitDirs = normalizedSourceDirs.getOrDefault(id, List.of());
                var localChanged = new TreeSet<String>();
                var localDeleted = new TreeSet<String>();
                var hasUnknownOrDescriptor = false;
                for (var p : changedPathsByUnit.getOrDefault(id, Set.of())) {
                    var rel = ug.relPathByAbsPath.get(p);
                    if (rel != null) {
                        localChanged.add(rel);
                        if (deletedPaths.contains(p)) {
                            localDeleted.add(rel);
                        }
                        if (UnitSourceLoader.isModuleInfo(p)
                                || rel.endsWith("/package-info.java")
                                || rel.equals("package-info.java")) {
                            hasUnknownOrDescriptor = true;
                        }
                    } else if (JavacExtractor.Session.isUnderAnyDir(p, unitDirs)) {
                        hasUnknownOrDescriptor = true;
                    }
                }

                var exportedTypes = new TreeSet<String>();
                var exportedAffectedFiles = new TreeSet<>(localChanged);
                expandReachable(localChanged, ug.directSubtypes, exportedAffectedFiles);
                for (var f : exportedAffectedFiles) {
                    exportedTypes.addAll(ug.allTypesByFile.getOrDefault(f, Set.of()));
                }
                if (intersects(localChanged, ug.generatedTriggerFiles)) {
                    exportedTypes.addAll(ug.generatedTypes);
                }
                var exportedDeletedPkgs = new TreeSet<String>();
                for (var f : localDeleted) {
                    var pkg = ug.packageByFile.get(f);
                    if (pkg != null && !pkg.isEmpty()) {
                        exportedDeletedPkgs.add(pkg);
                    }
                }
                var exportedOpaque = unitUpstream.opaque() || hasUnknownOrDescriptor || ug.hasModuleInfo;
                exportedDeltas.put(id, new UpstreamDelta(exportedTypes, exportedDeletedPkgs, exportedOpaque));

                if (unitUpstream.opaque()
                        || hasUnknownOrDescriptor
                        || ug.hasModuleInfo
                        || ug.totalFiles < 2
                        || intersects(localChanged, ug.generatedTriggerFiles)) {
                    continue;
                }

                var seeds = new TreeSet<>(localChanged);
                for (var typeFq : unitUpstream.changedTypes()) {
                    var byUnit = crossUnitConsumers.get(typeFq);
                    if (byUnit != null) {
                        seeds.addAll(byUnit.getOrDefault(id, Set.of()));
                    }
                }
                for (var pkg : unitUpstream.deletedPkgs()) {
                    var byUnit = crossUnitWildcardConsumers.get(pkg);
                    if (byUnit != null) {
                        seeds.addAll(byUnit.getOrDefault(id, Set.of()));
                    }
                }

                var baseIndex = checkpointIndices.getOrDefault(id, UnitIndex.EMPTY);
                if (needBytecode && baseIndex.isEmpty()) {
                    continue;
                }

                var compileFiles = new TreeSet<>(seeds);
                for (var s : seeds) {
                    if (localDeleted.contains(s)) {
                        expandReachable(Set.of(s), ug.reverseDeps, compileFiles);
                        var pkg = ug.packageByFile.get(s);
                        if (pkg != null) {
                            compileFiles.addAll(ug.wildcardPkgConsumers.getOrDefault(pkg, Set.of()));
                        }
                    } else {
                        compileFiles.addAll(ug.reverseDeps.getOrDefault(s, Set.of()));
                        var subs = new TreeSet<String>();
                        expandReachable(Set.of(s), ug.directSubtypes, subs);
                        for (var sub : subs) {
                            compileFiles.add(sub);
                            compileFiles.addAll(ug.reverseDeps.getOrDefault(sub, Set.of()));
                        }
                    }
                }
                compileFiles.removeAll(localDeleted);

                if (baseIndex.isEmpty()) {
                    // Leaf unit without cached bytecode (e.g. test source set): close under forward deps.
                    var forwardClosed = new TreeSet<>(compileFiles);
                    expandReachable(compileFiles, ug.forwardDeps, forwardClosed);
                    forwardClosed.removeAll(localDeleted);
                    compileFiles = forwardClosed;
                }

                if (intersects(compileFiles, ug.generatedTriggerFiles)) {
                    exportedTypes.addAll(ug.generatedTypes);
                    exportedDeltas.put(id, new UpstreamDelta(exportedTypes, exportedDeletedPkgs, exportedOpaque));
                    continue;
                }

                var maxFiles = baseIndex.isEmpty() ? (ug.totalFiles * 2) / 3 : (ug.totalFiles * 3) / 4;
                if (compileFiles.size() > maxFiles) {
                    continue;
                }

                // Also propagate any types in compileFiles that downstream units might consume.
                for (var f : compileFiles) {
                    exportedTypes.addAll(ug.allTypesByFile.getOrDefault(f, Set.of()));
                }
                exportedDeltas.put(id, new UpstreamDelta(exportedTypes, exportedDeletedPkgs, exportedOpaque));

                var excludedTypes = new TreeSet<String>();
                for (var f : compileFiles) {
                    excludedTypes.addAll(ug.topLevelTypesByFile.getOrDefault(f, Set.of()));
                }
                for (var f : localDeleted) {
                    excludedTypes.addAll(ug.topLevelTypesByFile.getOrDefault(f, Set.of()));
                }
                var selfClasspath = baseIndex.excludingTopLevelTypes(excludedTypes);
                plans.put(id, new PartialUnitPlan(compileFiles, localDeleted, selfClasspath));
            }
            return new PlanResult(plans, exportedDeltas);
        }

        private static boolean intersects(Set<String> a, Set<String> b) {
            if (a.isEmpty() || b.isEmpty()) return false;
            var smaller = a.size() <= b.size() ? a : b;
            var larger = a.size() <= b.size() ? b : a;
            for (var s : smaller) {
                if (larger.contains(s)) return true;
            }
            return false;
        }

        private static void addTypeName(Set<String> target, @Nullable String fqName) {
            if (fqName != null && !fqName.isEmpty() && !fqName.startsWith("java.")) {
                target.add(fqName);
            }
        }

        private static boolean isTypeDecl(DeclKind kind) {
            return kind == DeclKind.CLASS
                    || kind == DeclKind.INTERFACE
                    || kind == DeclKind.ENUM
                    || kind == DeclKind.RECORD
                    || kind == DeclKind.ANNOTATION;
        }

        private static void addRef(Map<String, Set<String>> map, String file, @Nullable String fqName) {
            if (fqName == null || fqName.isEmpty() || fqName.startsWith("java.")) {
                return;
            }
            map.computeIfAbsent(file, k -> new TreeSet<>()).add(fqName);
        }

        private static @Nullable String resolveKnownType(String fqName, Set<String> knownTypes) {
            if (knownTypes.contains(fqName)) return fqName;
            var cur = fqName;
            for (var dot = cur.lastIndexOf('.'); dot > 0; dot = cur.lastIndexOf('.')) {
                cur = cur.substring(0, dot);
                if (knownTypes.contains(cur)) return cur;
            }
            return null;
        }

        private static void scanImports(
                String relPath,
                String content,
                Map<String, Set<String>> refsByFile,
                Map<String, Set<String>> wildcardsByPkg) {
            var pos = 0;
            var len = content.length();
            while (pos < len) {
                var nl = content.indexOf('\n', pos);
                var end = nl >= 0 ? nl : len;
                var line = content.substring(pos, end).trim();
                pos = nl >= 0 ? nl + 1 : len;
                if (!line.startsWith("import ")) {
                    continue;
                }
                var semi = line.indexOf(';');
                if (semi <= 7) continue;
                var target = line.substring(7, semi).trim();
                var isStatic = target.startsWith("static ");
                if (isStatic) {
                    target = target.substring(7).trim();
                }
                if (target.endsWith(".*")) {
                    var prefix = target.substring(0, target.length() - 2);
                    if (isStatic) {
                        addRef(refsByFile, relPath, prefix);
                    } else {
                        wildcardsByPkg
                                .computeIfAbsent(prefix, k -> new TreeSet<>())
                                .add(relPath);
                    }
                } else {
                    addRef(refsByFile, relPath, target);
                }
            }
        }

        private static void expandReachable(Set<String> seeds, Map<String, Set<String>> edges, Set<String> out) {
            var queue = new ArrayDeque<>(seeds);
            var visited = new TreeSet<>(seeds);
            while (!queue.isEmpty()) {
                var cur = queue.poll();
                for (var next : edges.getOrDefault(cur, Set.of())) {
                    if (visited.add(next)) {
                        out.add(next);
                        queue.add(next);
                    }
                }
            }
        }
    }
}
