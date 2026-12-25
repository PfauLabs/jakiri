package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/** Which locks the program takes while it holds others. Two threads that take a pair in opposite orders can block each other. */
public final class LockOrder {
    /**
     * A place that takes a lock while it holds another.
     *
     * @param instruction what takes the lock, or the call of a method that does
     * @param through the methods from the one called to the one that takes the lock, empty if this method does
     */
    public record Step(Method method, Instruction instruction, String held, String taken, List<Method> through) {}

    /** Two locks that are taken in both orders. */
    public record Conflict(Step first, Step second) {}

    private static final int MAX_DEPTH = 6;

    private final FlowProgram program;
    private final Locks locks;
    /** The locks that a method takes, itself or through others, with the way there. */
    private final Map<String, Map<String, List<Method>>> taken = new HashMap<>();
    /** The first step for each pair, by the lock held and the one taken. */
    private final Map<String, Map<String, Step>> steps = new TreeMap<>();

    public LockOrder(FlowProgram program, Locks locks) {
        this.program = program;
        this.locks = locks;
        for (var method : program.methods()) {
            findSteps(method);
        }
    }

    public List<Conflict> conflicts() {
        var conflicts = new ArrayList<Conflict>();
        steps.forEach((held, byTaken) -> byTaken.forEach((lock, step) -> {
            var opposite = held.compareTo(lock) < 0
                    ? steps.getOrDefault(lock, Map.of()).get(held)
                    : null;
            if (opposite != null) {
                conflicts.add(new Conflict(step, opposite));
            }
        }));
        return conflicts;
    }

    private void findSteps(Method method) {
        var code = method.code();
        List<@Nullable Set<String>> held = null;
        for (var index = 0; index < code.size(); index++) {
            var i = code.get(index);
            var isTaking = Locks.isTaking(i);
            if (!isTaking && !i.isCall()) {
                continue;
            }
            held = held == null ? locks.heldIn(method) : held;
            var here = held.get(index);
            if (here == null || here.isEmpty()) {
                continue;
            }
            Map<String, List<Method>> next = new TreeMap<>();
            if (isTaking) {
                add(next, locks.globalName(method, i.arg(0)), List.of());
            } else {
                for (var target : program.fewTargets(i)) {
                    takenBy(target, 0).forEach((lock, way) -> add(next, lock, way(target, way)));
                }
            }
            for (var lock : here) {
                var name = Locks.globalName(method, lock);
                next.forEach((other, way) -> {
                    if (name != null && !next.containsKey(name) && !other.equals(name)) {
                        steps.computeIfAbsent(name, k -> new TreeMap<>())
                                .putIfAbsent(other, new Step(method, i, name, other, way));
                    }
                });
            }
        }
    }

    private static List<Method> way(Method first, List<Method> rest) {
        var way = new ArrayList<Method>();
        way.add(first);
        way.addAll(rest);
        return way;
    }

    private static void add(Map<String, List<Method>> all, @Nullable String lock, List<Method> way) {
        if (lock != null) {
            all.putIfAbsent(lock, way);
        }
    }

    private Map<String, List<Method>> takenBy(Method method, int depth) {
        var known = taken.get(method.key());
        if (known != null) {
            return known;
        }
        if (depth > MAX_DEPTH) {
            return Map.of();
        }
        Map<String, List<Method>> found = new TreeMap<>();
        // Cuts circles short.
        taken.put(method.key(), Map.of());
        if (!method.lock().isEmpty()) {
            add(found, Locks.globalName(method, method.lock()), List.of());
        }
        for (var i : method.code()) {
            if (Locks.isTaking(i)) {
                add(found, locks.globalName(method, i.arg(0)), List.of());
            } else if (i.isCall()) {
                for (var target : program.fewTargets(i)) {
                    takenBy(target, depth + 1).forEach((lock, way) -> add(found, lock, way(target, way)));
                }
            }
        }
        var result = Collections.unmodifiableMap(found);
        taken.put(method.key(), result);
        return result;
    }
}
