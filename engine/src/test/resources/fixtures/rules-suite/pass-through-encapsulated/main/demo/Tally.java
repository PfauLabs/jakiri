package demo;

import java.util.HashMap;
import java.util.Map;

final class Tally {
    private final Map<String, Integer> counts = new HashMap<>();

    void add(String key) {
        counts.merge(key, 1, Integer::sum);
    }

    boolean isEmpty() {
        return counts.isEmpty();
    }
}
