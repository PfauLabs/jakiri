package io.pfaulabs.jakiri.rules.clones;

import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/** Finds the pairs of methods that are worth comparing: those with subtrees of the same shape. */
@UtilityClass
final class Candidates {
    /** Smaller subtrees say little: {@code x.size()} is everywhere. */
    private static final int MIN_SUBTREE = 3;

    /** A shape that more methods have pairs only the first and the next ones in the list. */
    private static final int COMMON = 24;

    private record Use(int method, int count) {}

    static List<Code[]> find(List<Code> codes) {
        var byShape = new LinkedHashMap<Long, List<Use>>();
        for (var method = 0; method < codes.size(); method++) {
            var counts = new TreeMap<Long, Integer>();
            shape(codes.get(method), Code.ROOT, counts);
            for (var count : counts.entrySet()) {
                byShape.computeIfAbsent(count.getKey(), k -> new ArrayList<>()).add(new Use(method, count.getValue()));
            }
        }
        var shared = new HashMap<Long, Integer>();
        for (var uses : byShape.values()) {
            var isCommon = uses.size() > COMMON;
            for (var i = 0; i < uses.size(); i++) {
                var reach = isCommon && i > 0 ? i + 2 : uses.size();
                for (var j = i + 1; j < Math.min(uses.size(), reach); j++) {
                    var a = uses.get(i);
                    var b = uses.get(j);
                    shared.merge(((long) a.method << 32) | b.method, Math.min(a.count, b.count), Integer::sum);
                }
            }
        }
        return shared.entrySet().stream()
                .filter(e -> e.getValue() >= 2)
                .map(Map.Entry::getKey)
                .sorted()
                .map(pair -> new Code[] {codes.get((int) (pair >> 32)), codes.get(pair.intValue())})
                .toList();
    }

    /** The hash of a subtree without the names of locals and the values of literals. */
    private static long shape(Code code, int at, Map<Long, Integer> counts) {
        var node = code.node(at);
        var hash = 31L * node.kind().hashCode();
        if (!code.isLocal(at) && !code.isLiteral(at)) {
            hash += node.label().hashCode();
        }
        for (var kid : code.kids(at)) {
            hash = hash * 1_000_003L + shape(code, kid, counts);
        }
        hash ^= hash >>> 29;
        if (code.weight(at) >= MIN_SUBTREE) {
            counts.merge(hash, 1, Integer::sum);
        }
        return hash;
    }
}
