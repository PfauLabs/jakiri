package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.PackageDepFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Reports strongly connected dependency cycles among production packages using iterative Tarjan SCC.
 */
@UtilityClass
public final class PackageCycleRule {

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("package-cycle");
        Set<String> ownPackages = program.allProdPackages;
        if (ownPackages.size() < 2) {
            return List.of();
        }

        Map<String, Set<String>> graph = new TreeMap<>();
        Map<String, PackageDepFact> edgeEvidence = new HashMap<>();
        for (String pkg : ownPackages) {
            graph.put(pkg, new TreeSet<>());
        }

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (PackageDepFact dep : u.packageDeps()) {
                if (ownPackages.contains(dep.fromPackage())
                        && ownPackages.contains(dep.toPackage())
                        && !dep.fromPackage().equals(dep.toPackage())) {
                    graph.get(dep.fromPackage()).add(dep.toPackage());
                    edgeEvidence.putIfAbsent(dep.fromPackage() + "->" + dep.toPackage(), dep);
                }
            }
        }

        List<List<String>> sccs = tarjanScc(graph);
        List<Finding.Item> findings = new ArrayList<>();

        for (List<String> scc : sccs) {
            if (scc.size() < 2) {
                continue;
            }
            Collections.sort(scc);
            Set<String> memberSet = new HashSet<>(scc);

            List<String> evidence = new ArrayList<>();
            Pos anchor = null;
            for (String from : scc) {
                for (String to : graph.getOrDefault(from, Set.of())) {
                    if (memberSet.contains(to)) {
                        PackageDepFact edge = edgeEvidence.get(from + "->" + to);
                        if (edge != null) {
                            if (anchor == null) {
                                anchor = new Pos(edge.file(), 0, 0, edge.line(), 1, edge.line(), 1);
                            }
                            if (evidence.size() < 8) {
                                evidence.add("`" + from + "` -> `" + to + "` (" + edge.file() + ":" + edge.line() + ")");
                            }
                        }
                    }
                }
            }
            if (anchor == null) {
                continue;
            }

            String key = String.join(" <-> ", scc);
            findings.add(new Finding.Item(
                    rule,
                    key,
                    "package cycle across " + scc.size() + " packages: " + key,
                    anchor,
                    evidence,
                    "break the cycle by moving shared types into a lower-level package or inverting one dependency",
                    "these packages are intentionally mutually recursive — suppress with `" + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class TarjanFrame {
        final String node;
        final List<String> neighbors;
        int edgeIdx;
    }

    private static List<List<String>> tarjanScc(Map<String, Set<String>> graph) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> lowlink = new HashMap<>();
        Set<String> onStack = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>();
        List<List<String>> sccs = new ArrayList<>();
        int nextIndex = 0;

        for (String start : graph.keySet()) {
            if (index.containsKey(start)) {
                continue;
            }
            Deque<TarjanFrame> callStack = new ArrayDeque<>();
            nextIndex = discover(start, nextIndex, graph, index, lowlink, stack, onStack, callStack);

            while (!callStack.isEmpty()) {
                TarjanFrame f = callStack.peek();
                if (f.edgeIdx < f.neighbors.size()) {
                    String w = f.neighbors.get(f.edgeIdx++);
                    if (!index.containsKey(w)) {
                        nextIndex = discover(w, nextIndex, graph, index, lowlink, stack, onStack, callStack);
                    } else if (onStack.contains(w)) {
                        lowlink.put(f.node, Math.min(lowlink.get(f.node), index.get(w)));
                    }
                } else {
                    callStack.pop();
                    if (lowlink.get(f.node).equals(index.get(f.node))) {
                        List<String> comp = new ArrayList<>();
                        while (true) {
                            String w = stack.pop();
                            onStack.remove(w);
                            comp.add(w);
                            if (w.equals(f.node)) break;
                        }
                        sccs.add(comp);
                    }
                    if (!callStack.isEmpty()) {
                        String parent = callStack.peek().node;
                        lowlink.put(parent, Math.min(lowlink.get(parent), lowlink.get(f.node)));
                    }
                }
            }
        }
        return sccs;
    }

    private static int discover(
            String node,
            int nextIndex,
            Map<String, Set<String>> graph,
            Map<String, Integer> index,
            Map<String, Integer> lowlink,
            Deque<String> stack,
            Set<String> onStack,
            Deque<TarjanFrame> callStack
    ) {
        index.put(node, nextIndex);
        lowlink.put(node, nextIndex);
        stack.push(node);
        onStack.add(node);
        callStack.push(new TarjanFrame(node, List.copyOf(graph.getOrDefault(node, Set.of()))));
        return nextIndex + 1;
    }
}
