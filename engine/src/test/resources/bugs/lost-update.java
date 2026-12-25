package demo;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class Main {
    private final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private final AtomicInteger shared = new AtomicInteger();
    private final AtomicInteger mine = new AtomicInteger();

    void count(String word) {
        var old = counts.getOrDefault(word, 0);
        counts.put(word, old + 1); // bad
    }

    synchronized void countAlone(String word) {
        counts.merge(word, 1, Integer::sum);
    }

    String cached(String key) {
        var value = cache.get(key);
        if (value == null) {
            value = key.toUpperCase(Locale.ROOT);
            cache.put(key, value);
        }
        return value;
    }

    void next() {
        shared.incrementAndGet();
        shared.set(shared.get() * 2); // bad
        mine.set(mine.get() + 1);
    }

    public static void main(String[] args) {
        var main = new Main();
        main.count("a");
        main.countAlone("a");
        main.next();
        System.out.println(main.cached("a"));
    }
}
