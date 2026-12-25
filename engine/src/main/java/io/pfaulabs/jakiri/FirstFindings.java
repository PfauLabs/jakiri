package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Impact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/// Picks the few findings that are worth a look before all the others.
@UtilityClass
final class FirstFindings {
    private static final int MAX = 5;

    /// The bugs that matter most, from as many different rules as there are.
    static List<Finding.Item> in(List<Finding.Item> findings) {
        var bugs = findings.stream()
                .filter(f -> Impact.of(f.rule()) != Impact.LOW)
                .sorted(Comparator.comparingInt((Finding.Item f) -> Impact.urgency(f.rule())))
                .toList();
        // Whoever can read all of it needs no selection.
        if (findings.size() <= MAX) {
            return List.of();
        }
        var seen = new TreeMap<String, Integer>();
        var turns = new ArrayList<List<Finding.Item>>();
        for (var bug : bugs) {
            var turn = seen.merge(bug.rule().name(), 1, Integer::sum) - 1;
            while (turns.size() <= turn) {
                turns.add(new ArrayList<>());
            }
            turns.get(turn).add(bug);
        }
        return turns.stream().flatMap(List::stream).limit(MAX).toList();
    }
}
