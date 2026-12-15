package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.PackageDepFact;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Reports strongly connected dependency cycles among production packages using iterative Tarjan SCC.
 */
public final class PackageCycleRule {
    private PackageCycleRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("package-cycle");
        Set<String> ownPackages = program.allProdPackages;
        if (ownPackages.size() < 2) {
            return List.of();
        }

        Map<String, Set<String>> graph = new TreeMap<>();
        Map<String, PackageDepFact> edgeEvidence = new TreeMap<>();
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
            Set<String> memberSet = new TreeSet<>(scc);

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

    private static List<List<String>> tarjanScc(Map<String, Set<String>> graph) {
        Map<String, Integer> index = new TreeMap<>();
        Map<String, Integer> lowlink = new TreeMap<>();
        Set<String> onStack = new TreeSet<>();
        Deque<String> stack = new ArrayDeque<>();
        List<List<String>> sccs = new ArrayList<>();
        int[] nextIndex = {0};

        record Frame(String node, List<String> neighbors, int edgeIdx) {}

        for (String start : graph.keySet()) {
            if (index.containsKey(start)) {
                continue;
            }
            Deque<Frame> callStack = new ArrayDeque<>();
            index.put(start, nextIndex[0]);
            lowlink.put(start, nextIndex[0]);
            nextIndex[0]++;
            stack.push(start);
            onStack.add(start);
            callStack.push(new Frame(start, List.copyOf(graph.getOrDefault(start, Set.of())), 0));

            while (!callStack.isEmpty()) {
                Frame f = callStack.pop();
                if (f.edgeIdx() < f.neighbors().size()) {
                    String w = f.neighbors().get(f.edgeIdx());
                    callStack.push(new Frame(f.node(), f.neighbors(), f.edgeIdx() + 1));
                    if (!index.containsKey(w)) {
                        index.put(w, nextIndex[0]);
                        lowlink.put(w, nextIndex[0]);
                        nextIndex[0]++;
                        stack.push(w);
                        onStack.add(w);
                        callStack.push(new Frame(w, List.copyOf(graph.getOrDefault(w, Set.of())), 0));
                    } else if (onStack.contains(w)) {
                        lowlink.put(f.node(), Math.min(lowlink.get(f.node()), index.get(w)));
                    }
                } else {
                    if (lowlink.get(f.node()).equals(index.get(f.node()))) {
                        List<String> comp = new ArrayList<>();
                        while (true) {
                            String w = stack.pop();
                            onStack.remove(w);
                            comp.add(w);
                            if (w.equals(f.node())) break;
                        }
                        sccs.add(comp);
                    }
                    if (!callStack.isEmpty()) {
                        String parent = callStack.peek().node();
                        lowlink.put(parent, Math.min(lowlink.get(parent), lowlink.get(f.node())));
                    }
                }
            }
        }
        return sccs;
    }
}
