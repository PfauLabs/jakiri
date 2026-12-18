package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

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
        boolean hasCycle
) {
    record Subgraph(
            List<UnitModel> ordered,
            Map<String, Set<String>> directDeps,
            Map<String, Set<String>> reverseDeps
    ) {}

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
            Map<String, UnitModel> byId,
            Map<String, Set<String>> directDeps,
            Map<String, Set<String>> reverseDeps
    ) {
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
            List<UnitModel> result
    ) {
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
            List<UnitModel> result
    ) {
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
}
