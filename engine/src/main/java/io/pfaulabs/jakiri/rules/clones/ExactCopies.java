package io.pfaulabs.jakiri.rules.clones;

import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.LinkedHashMap;
import java.util.List;
import lombok.experimental.UtilityClass;

/** Groups of methods with the same signature and body. */
@UtilityClass
final class ExactCopies {
    /**
     * Copies may call copies of each other's helpers, so each round takes the copies found so far for one method, until
     * a round finds no more.
     */
    static List<List<Code>> find(List<Code> codes) {
        while (true) {
            var groups = new LinkedHashMap<List<String>, List<Code>>();
            for (var code : codes) {
                groups.computeIfAbsent(tokens(code), k -> new ArrayList<>()).add(code);
            }
            var copies =
                    groups.values().stream().filter(group -> group.size() > 1).toList();
            var hasNews = false;
            for (var group : copies) {
                for (var code : group) {
                    hasNews |= code.copies(group.getFirst());
                }
            }
            if (!hasNews) {
                return copies;
            }
        }
    }

    private static List<String> tokens(Code code) {
        var tokens = new ArrayList<String>(code.count() + 1);
        tokens.add(code.fact().header().toString());
        var locals = new HashMap<Integer, Integer>();
        for (var at = 0; at < code.count(); at++) {
            var node = code.node(at);
            var what = code.isLocal(at)
                    ? "$" + locals.computeIfAbsent(node.local(), k -> locals.size())
                    : code.isRecursion(at) ? "itself" : code.label(at);
            var type = switch (node.kind()) {
                case "PARAMETER", "VARIABLE", "METHOD", "METHOD_INVOCATION", "NEW_CLASS", "LAMBDA_EXPRESSION" ->
                    node.type();
                default -> "";
            };
            tokens.add(node.size() + node.kind() + ' ' + what + ' ' + type);
        }
        return tokens;
    }
}
