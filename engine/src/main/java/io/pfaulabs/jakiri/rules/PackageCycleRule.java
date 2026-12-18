package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.PackageDepFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports strongly connected dependency cycles among production packages using iterative Tarjan SCC.
 */
@UtilityClass
public final class PackageCycleRule {
    private static final Comparator<PackageDepFact> EDGE_ORDER =
            Comparator.comparing(PackageDepFact::file).thenComparingInt(PackageDepFact::line);

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var ownPackages = program.allProdPackages;
        if (ownPackages.size() < 2) {
            return List.of();
        }

        var edgeEvidence = new HashMap<String, PackageDepFact>();
        var graph = buildPackageGraph(program, ownPackages, edgeEvidence);
        var findings = new ArrayList<Finding.Item>();

        for (var scc : new TarjanScc(graph).compute()) {
            if (scc.size() < 2) {
                continue;
            }
            var item = buildCycleFinding(rule, scc, graph, edgeEvidence);
            if (item != null) {
                findings.add(item);
            }
        }
        return List.copyOf(findings);
    }

    private static Map<String, Set<String>> buildPackageGraph(
            Program program,
            Set<String> ownPackages,
            Map<String, PackageDepFact> edgeEvidence
    ) {
        var graph = new TreeMap<String, Set<String>>();
        for (var pkg : ownPackages) {
            graph.put(pkg, new TreeSet<>());
        }
        for (var u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (var dep : u.packageDeps()) {
                if (program.isProductionFile(dep.file())
                        && ownPackages.contains(dep.fromPackage())
                        && ownPackages.contains(dep.toPackage())
                        && !dep.fromPackage().equals(dep.toPackage())) {
                    graph.computeIfAbsent(dep.fromPackage(), k -> new TreeSet<>()).add(dep.toPackage());
                    edgeEvidence.merge(
                            dep.fromPackage() + "->" + dep.toPackage(),
                            dep,
                            (a, b) -> EDGE_ORDER.compare(a, b) <= 0 ? a : b
                    );
                }
            }
        }
        return graph;
    }

    private static Finding.@Nullable Item buildCycleFinding(
            Rules.Rule rule,
            List<String> scc,
            Map<String, Set<String>> graph,
            Map<String, PackageDepFact> edgeEvidence
    ) {
        Collections.sort(scc);
        var memberSet = new HashSet<>(scc);
        var evidence = new ArrayList<String>();
        Pos anchor = null;

        for (var from : scc) {
            for (var to : graph.getOrDefault(from, Set.of())) {
                if (!memberSet.contains(to)) {
                    continue;
                }
                var edge = edgeEvidence.get(from + "->" + to);
                if (edge == null) {
                    continue;
                }
                if (anchor == null) {
                    anchor = new Pos(edge.file(), 0, 0, edge.line(), 1, edge.line(), 1);
                }
                if (evidence.size() < 8) {
                    evidence.add("`" + from + "` -> `" + to + "` (" + edge.file() + ":" + edge.line() + ")");
                }
            }
        }
        if (anchor == null) {
            return null;
        }
        var key = String.join(" <-> ", scc);
        return new Finding.Item(
                rule,
                key,
                "package cycle across " + scc.size() + " packages: " + key,
                anchor,
                evidence,
                "break the cycle by moving shared types into a lower-level package or inverting one dependency",
                "these packages are intentionally mutually recursive — suppress with `" + rule.suppression() + "`",
                null
        );
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class TarjanFrame {
        final String node;
        final List<String> neighbors;
        int edgeIdx;
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class TarjanScc {
        private final Map<String, Set<String>> graph;
        private final Map<String, Integer> index = new HashMap<>();
        private final Map<String, Integer> lowlink = new HashMap<>();
        private final Set<String> onStack = new HashSet<>();
        private final Deque<String> stack = new ArrayDeque<>();
        private final List<List<String>> sccs = new ArrayList<>();
        private int nextIndex;

        List<List<String>> compute() {
            for (var start : graph.keySet()) {
                if (index.containsKey(start)) {
                    continue;
                }
                var callStack = new ArrayDeque<TarjanFrame>();
                discover(start, callStack);

                while (!callStack.isEmpty()) {
                    var f = callStack.peek();
                    if (f.edgeIdx < f.neighbors.size()) {
                        var w = f.neighbors.get(f.edgeIdx++);
                        if (!index.containsKey(w)) {
                            discover(w, callStack);
                        } else if (onStack.contains(w)) {
                            lowlink.put(
                                    f.node,
                                    Math.min(
                                            Objects.requireNonNull(lowlink.get(f.node)),
                                            Objects.requireNonNull(index.get(w))
                                    )
                            );
                        }
                    } else {
                        callStack.pop();
                        if (Objects.equals(lowlink.get(f.node), index.get(f.node))) {
                            var comp = new ArrayList<String>();
                            while (true) {
                                var w = stack.pop();
                                onStack.remove(w);
                                comp.add(w);
                                if (w.equals(f.node)) break;
                            }
                            sccs.add(comp);
                        }
                        if (!callStack.isEmpty()) {
                            var parent = callStack.peek().node;
                            lowlink.put(
                                    parent,
                                    Math.min(
                                            Objects.requireNonNull(lowlink.get(parent)),
                                            Objects.requireNonNull(lowlink.get(f.node))
                                    )
                            );
                        }
                    }
                }
            }
            return sccs;
        }

        private void discover(String node, Deque<TarjanFrame> callStack) {
            index.put(node, nextIndex);
            lowlink.put(node, nextIndex);
            nextIndex++;
            stack.push(node);
            onStack.add(node);
            callStack.push(new TarjanFrame(node, List.copyOf(graph.getOrDefault(node, Set.of()))));
        }
    }
}
