package io.pfaulabs.jakiri.rules;

import java.util.HashMap; // determinism: lookup only
import java.util.Map;

/**
 * Generates deterministic, occurrence-numbered finding keys ({@code baseKey#1}, {@code baseKey#2}, ...)
 * for rules that emit multiple findings sharing a base key in sorted source order.
 */
public final class OccurrenceCounter {
    private final Map<String, Integer> counts = new HashMap<>();

    public String nextKey(String baseKey) {
        return baseKey + "#" + counts.merge(baseKey, 1, Integer::sum);
    }
}
