package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** The locks that a method holds at each access to a field. */
public final class Locks {
    /**
     * A read or a write of a field.
     *
     * @param held the locks held there: {@code this}, the key of a field with a lock object, or the name of a class
     */
    public record Access(Method method, Instruction instruction, boolean isWrite, Set<String> held) {}

    static final String THIS = "this";
    private static final Set<String> TAKES = Set.of("lock", "lockInterruptibly");

    private final FlowProgram program;
    private final Functions functions;
    /** The accesses by the key of the field. */
    private final Map<String, List<Access>> accesses = new TreeMap<>();
    /** The locks that all callers of a private method hold. */
    private final Map<String, Set<String>> heldByCallers = new HashMap<>();

    private final Set<String> construction = new HashSet<>();
    /** The locks that at least one caller of a method holds. */
    private final Map<String, Set<String>> heldBySomeCaller = new HashMap<>();

    public Locks(FlowProgram program, Functions functions) {
        this.program = program;
        this.functions = functions;
        findCallers();
        for (var method : program.methods()) {
            var held = heldIn(method);
            for (var index = 0; index < method.code().size(); index++) {
                var i = method.code().get(index);
                var here = held.get(index);
                if (here != null && (i.op() == Op.GET_FIELD || i.op() == Op.SET_FIELD)) {
                    accesses.computeIfAbsent(i.symbol(), k -> new ArrayList<>())
                            .add(new Access(method, i, i.op() == Op.SET_FIELD, here));
                }
            }
        }
    }

    /** Whether the method takes the lock itself, rather than runs while a caller holds it. */
    public boolean takes(Method method, String lock) {
        return method.lock().equals(lock)
                || method.code().stream()
                        .anyMatch(i -> isTaking(i) && nameOf(method, i.arg(0)).equals(lock));
    }

    /** Whether some caller holds the lock while it runs the method. */
    public boolean isCalledWith(Method method, String lock) {
        return heldBySomeCaller.getOrDefault(method.key(), Set.of()).contains(lock);
    }

    static boolean isTaking(Instruction i) {
        return i.op() == Op.LOCK
                || (i.op() == Op.CALL
                        && i.symbol().startsWith("java.util.concurrent.locks.")
                        && TAKES.contains(i.name()));
    }

    public Map<String, List<Access>> accesses() {
        return Collections.unmodifiableMap(accesses);
    }

    /**
     * What a method holds when it starts, because everything that calls it does. Methods that nothing in the program calls
     * hold nothing. The others start out as holding every lock and lose those that some caller does not have.
     */
    private void findCallers() {
        var calls = new ArrayList<Call>();
        for (var method : program.methods()) {
            for (var index = 0; index < method.code().size(); index++) {
                var i = method.code().get(index);
                var isFunction = i.op() == Op.LAMBDA || i.op() == Op.METHOD_REFERENCE;
                if (i.isCall() || isFunction) {
                    for (var target : isFunction ? functions.targets(i) : program.targets(i)) {
                        // A call on another object says nothing about the locks of that one.
                        var isSame = isFunction
                                ? runsHere(method, i.to())
                                : i.op() == Op.CALL_STATIC || i.arg(0) == method.self();
                        calls.add(new Call(method, index, target, isSame));
                    }
                }
            }
        }
        var byCaller = new TreeMap<String, List<Call>>();
        calls.forEach(c ->
                byCaller.computeIfAbsent(c.from().key(), k -> new ArrayList<>()).add(c));
        findConstruction(calls);
        var called = new TreeSet<String>();
        calls.stream()
                .filter(c -> !isConstruction(c.from()))
                .forEach(c -> called.add(c.target().key()));
        var pending = new TreeSet<String>();
        for (var method : program.methods()) {
            if (!called.contains(method.key())) {
                heldByCallers.put(method.key(), Set.of());
                pending.add(method.key());
            }
        }
        while (!pending.isEmpty()) {
            var key = pending.first();
            pending.remove(key);
            var caller = program.method(key);
            if (caller == null || isConstruction(caller)) {
                // Nobody else has the object while its constructor runs.
                continue;
            }
            var held = heldIn(caller);
            for (var call : byCaller.getOrDefault(key, List.of())) {
                var now = held.get(call.index());
                if (now == null) {
                    continue;
                }
                var here = call.isOnSameObject() ? now : Set.<String>of();
                heldBySomeCaller
                        .computeIfAbsent(call.target().key(), k -> new TreeSet<>())
                        .addAll(here);
                var known = heldByCallers.get(call.target().key());
                var joined = known == null ? here : common(known, here);
                if (!joined.equals(known)) {
                    heldByCallers.put(call.target().key(), joined);
                    pending.add(call.target().key());
                }
            }
        }
    }

    /** A call of the method by code that does not hold the lock, or null if there is none. */
    public FlowProgram.@Nullable Caller callerWithout(Method method, String lock) {
        for (var caller : program.callers(method)) {
            var held = heldIn(caller.method()).get(caller.method().code().indexOf(caller.call()));
            if (held != null && !held.contains(lock) && !isConstruction(caller.method())) {
                return caller;
            }
        }
        return null;
    }

    /** Finds the methods that only constructors call, directly or through each other. */
    private void findConstruction(List<Call> calls) {
        var callers = new TreeMap<String, Set<Method>>();
        calls.forEach(c ->
                callers.computeIfAbsent(c.target().key(), k -> new HashSet<>()).add(c.from()));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var entry : callers.entrySet()) {
                if (entry.getValue().stream().allMatch(this::isConstruction)) {
                    isChanged |= construction.add(entry.getKey());
                }
            }
        }
    }

    /** Whether the method only runs while its object is made, so that no other thread can have the object yet. */
    public boolean isConstruction(Method method) {
        return method.isConstructor() || method.name().startsWith("<") || construction.contains(method.key());
    }

    private record Call(Method from, int index, Method target, boolean isOnSameObject) {}

    /** Whether the method runs the function in a register itself, as in {@code items.forEach(...)}. */
    private boolean runsHere(Method method, int function) {
        var users =
                method.code().stream().filter(i -> i.args().contains(function)).toList();
        return !users.isEmpty() && users.stream().allMatch(i -> i.isCall() && functions.runsItsArguments(i));
    }

    private static Set<String> common(Set<String> a, Set<String> b) {
        var both = new TreeSet<>(a);
        both.retainAll(b);
        return both;
    }

    /** The locks held at each instruction, on every way to it, and null for one that nothing gets to. */
    List<@Nullable Set<String>> heldIn(Method method) {
        var code = method.code();
        var held = new ArrayList<@Nullable Set<String>>(Collections.nCopies(code.size(), null));
        if (code.isEmpty()) {
            return held;
        }
        var start = new TreeSet<String>(heldByCallers.getOrDefault(method.key(), Set.of()));
        if (!method.lock().isEmpty()) {
            start.add(method.lock());
        }
        var blocks = new Blocks(method);
        var pending = new TreeSet<Integer>(Set.of(0));
        held.set(0, start);
        while (!pending.isEmpty()) {
            var number = pending.first();
            pending.remove(number);
            var block = blocks.get(number);
            var now = new TreeSet<>(Objects.requireNonNull(held.get(block.from())));
            for (var index = block.from(); index < block.to(); index++) {
                held.set(index, Set.copyOf(now));
                var i = code.get(index);
                apply(method, i, now);
                for (var handler : block.handlers()) {
                    arrive(held, blocks.get(handler).from(), now, pending, handler);
                }
            }
            for (var next : block.next()) {
                arrive(held, blocks.get(next).from(), now, pending, next);
            }
        }
        return held;
    }

    private static void arrive(
            List<@Nullable Set<String>> held, int at, Set<String> now, Set<Integer> pending, int block) {
        var known = held.get(at);
        var joined = known == null ? Set.copyOf(now) : common(known, now);
        if (!joined.equals(known)) {
            held.set(at, joined);
            pending.add(block);
        }
    }

    private void apply(Method method, Instruction i, Set<String> now) {
        if (i.op() == Op.LOCK) {
            now.add(nameOf(method, i.arg(0)));
        } else if (i.op() == Op.UNLOCK) {
            now.remove(nameOf(method, i.arg(0)));
        } else if (i.op() == Op.CALL && i.symbol().startsWith("java.util.concurrent.locks.")) {
            var name = i.name();
            if (TAKES.contains(name)) {
                now.add(nameOf(method, i.arg(0)));
            } else if (name.equals("unlock")) {
                now.remove(nameOf(method, i.arg(0)));
            }
        }
    }

    private boolean isSelf(Method method, int register) {
        return register == method.self()
                || functions.origins(method, register).stream()
                        .anyMatch(i -> i.op() == Op.GET_FIELD && i.symbol().contains("#this$"));
    }

    /** What to call the lock in a register anywhere in the program, or null for one that only this method knows. */
    @Nullable String globalName(Method method, int register) {
        return globalName(method, nameOf(method, register));
    }

    /** The same for a name that {@link #heldIn} gives. */
    static @Nullable String globalName(Method method, String name) {
        if (name.equals(THIS)) {
            return method.owner();
        }
        return name.startsWith(method.key()) ? null : name;
    }

    /** What to call the lock in a register, the same in every method that uses it. */
    private String nameOf(Method method, int register) {
        if (isSelf(method, register)) {
            return THIS;
        }
        var origins = functions.origins(method, register);
        if (origins.size() == 1) {
            var origin = origins.get(0);
            if (origin.op() == Op.GET_FIELD) {
                return origin.symbol();
            }
            if (origin.op() == Op.CONSTANT) {
                return origin.symbol();
            }
            if (origin.isCall() && !origin.args().isEmpty()) {
                // The read or write lock of a ReadWriteLock counts as the lock itself.
                return nameOf(method, origin.arg(0));
            }
        }
        return method.key() + "#" + register;
    }
}
