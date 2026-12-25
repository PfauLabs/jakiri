package demo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class Main {
    private final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
    private final AtomicInteger all = new AtomicInteger();

    void count(String word, int times) {
        counts.put(word, counts.getOrDefault(word, 0) + times);
        all.set(all.get() + times);
    }

    void next() {
        all.incrementAndGet();
    }

    public static void main(String[] args) throws Exception {
        new Main().count("a", 1);
        new Main().next();
    }
}
// fixed:
package demo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class Main {
    private final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
    private final AtomicInteger all = new AtomicInteger();

    void count(String word, int times) {
        counts.merge(word, times, Integer::sum);
        all.addAndGet(times);
    }

    void next() {
        all.incrementAndGet();
    }

    public static void main(String[] args) throws Exception {
        new Main().count("a", 1);
        new Main().next();
    }
}
