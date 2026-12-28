package io.pfaulabs.jakiri.rules.exceptions;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Region;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Finds loops that a flag stops, as in `while (isActive)`, where the class clears the flag before it interrupts its
/// thread. An interrupt that such a loop restored would end every pause that comes after it.
@RequiredArgsConstructor
final class StoppableLoops {
    private static final Set<String> GETTERS = Set.of("get", "getAcquire", "getPlain");
    private static final Set<String> SETTERS = Set.of("set", "compareAndSet", "getAndSet", "lazySet", "setRelease");
    private static final List<String> UNCHECKED = List.of("java.lang.RuntimeException", "java.lang.Error");
    private static final String THROWABLE = "java.lang.Throwable";
    private static final int MAX_CALLS = 2;

    private final CodeFlow flow;
    /// Whether something writes a value into a field and then interrupts a thread, by both.
    private final Map<String, Boolean> stops = new TreeMap<>();
    private final Map<String, Way> ways = new TreeMap<>();

    /// Whether a loop goes on after the exception and asks its flag.
    boolean isAround(CatchFact caught) {
        // The code of a `finally` is there several times, and only one of them may go on with the loop.
        return startsOf(flow, caught).stream().anyMatch(h -> isInLoop(h.method(), h.at(), 0));
    }

    /// Where the code of a `catch` begins.
    record Handler(Method method, int at) {}

    /// The handlers that a `catch` became. There are several if it is in a `finally`.
    static List<Handler> startsOf(CodeFlow flow, CatchFact caught) {
        return flow.program().methods().stream()
                .filter(m -> m.file().equals(caught.pos().file()))
                .flatMap(m -> m.regions().stream()
                        .filter(r -> r.types().stream().anyMatch(caught.caughtTypes()::contains))
                        .mapToInt(Region::handler)
                        .distinct()
                        .filter(at -> {
                            var start = m.code().get(at).start();
                            return caught.pos().startOffset() <= start
                                    && start < caught.pos().endOffset();
                        })
                        .mapToObj(at -> new Handler(m, at)))
                .toList();
    }

    private boolean isInLoop(Method method, int at, int calls) {
        var way = ways.computeIfAbsent(method.key(), k -> wayOf(method));
        if (way.comesBack(at, new BitSet())) {
            return !way.comesBack(at, way.asking());
        }
        // `while (isActive) pause();`
        var callers = flow.program().callers(method);
        return calls < MAX_CALLS
                && !callers.isEmpty()
                && callers.stream()
                        .allMatch(c -> isInLoop(c.method(), c.method().code().indexOf(c.call()), calls + 1));
    }

    /// How the code of a method goes on.
    ///
    /// @param next the instructions that can come right after each one, also in the handlers of what it throws
    /// @param asking those that lead straight to a flag whose value ends the loop when the thread is stopped
    private record Way(List<List<Integer>> next, BitSet asking) {
        /// Whether the code can come from `at` to it again without some instructions.
        private boolean comesBack(int at, BitSet without) {
            var seen = new BitSet();
            var pending = new ArrayDeque<>(next.get(at));
            while (!pending.isEmpty()) {
                int i = pending.remove();
                if (i < next.size() && !without.get(i) && !seen.get(i)) {
                    seen.set(i);
                    pending.addAll(next.get(i));
                }
            }
            return seen.get(at);
        }
    }

    private Way wayOf(Method method) {
        var next = new ArrayList<List<Integer>>();
        var asking = new BitSet();
        // Where the instructions begin that lead straight to this one. An exception that is declared may keep the
        // code from its flag round after round, as with a server that is down. One that nobody declares does not
        // count, or `log.info` before the flag would be enough.
        var start = 0;
        for (var at = 0; at < method.code().size(); at++) {
            var i = method.code().get(at);
            var after = following(method, at);
            var isStraight = after.equals(List.of(at + 1));
            var expected = handlersOf(flow, method, at, thrownBy(flow, i));
            after.addAll(expected);
            if (isRun(i)) {
                after.addAll(handlersOf(flow, method, at, UNCHECKED));
            }
            next.add(after);
            if (isExit(method, at)) {
                asking.set(start, at + 1);
            }
            if (!isStraight || !expected.isEmpty()) {
                start = at + 1;
            }
        }
        return new Way(next, asking);
    }

    private boolean isExit(Method method, int asked) {
        var jump = method.code().get(asked);
        var flag = jump.op() == Op.JUMP_IF ? flagIn(method, jump.arg(0), 0) : null;
        return flag != null
                && ((isStop(flag, true) && isWayOut(method, jump.target(), asked))
                        || (isStop(flag, false) && isWayOut(method, asked + 1, asked)));
    }

    /// Whether the code never comes back to the flag. A call that fails on the way does not count.
    private boolean isWayOut(Method method, int from, int asked) {
        return !reachable(method, List.of(from)).get(asked);
    }

    /// The instructions that can come after some others, if no call fails.
    private BitSet reachable(Method method, List<Integer> from) {
        var seen = new BitSet();
        var pending = new ArrayDeque<>(from);
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (at >= method.code().size() || seen.get(at)) {
                continue;
            }
            seen.set(at);
            pending.addAll(following(method, at));
            var i = method.code().get(at);
            if (i.op() == Op.THROW) {
                pending.addAll(handlersOf(flow, method, at, thrownBy(flow, i)));
            }
        }
        return seen;
    }

    static List<Integer> following(Method method, int at) {
        var i = method.code().get(at);
        var next = new ArrayList<Integer>();
        if (i.op() != Op.JUMP && i.op() != Op.RETURN && i.op() != Op.THROW) {
            next.add(at + 1);
        }
        if (i.target() != Instruction.NONE) {
            next.add(i.target());
        }
        return next;
    }

    /// The handlers that exceptions of some types may go to. The first one that catches a type keeps it.
    static List<Integer> handlersOf(CodeFlow flow, Method method, int at, List<String> thrown) {
        var left = new ArrayList<>(thrown);
        var handlers = new ArrayList<Integer>();
        for (var region : method.handlersAt(at)) {
            var caught = region.types().isEmpty() ? List.of(THROWABLE) : region.types();
            if (left.stream().anyMatch(t -> caught.stream().anyMatch(c -> isRelated(flow, t, c)))) {
                handlers.add(region.handler());
            }
            left.removeIf(t -> caught.stream().anyMatch(c -> flow.program().isSubtype(t, c)));
        }
        return handlers;
    }

    /// The exceptions that an instruction throws, or that the method it calls declares.
    static List<String> thrownBy(CodeFlow flow, Instruction i) {
        if (i.op() == Op.THROW) {
            return List.of(i.type().isEmpty() ? THROWABLE : i.type());
        }
        if (!isRun(i)) {
            return List.of();
        }
        var method = flow.program().method(i.symbol());
        var library = flow.program().libraryMethod(i.symbol());
        return method != null ? method.thrown() : library != null ? library.thrown() : List.of();
    }

    static boolean isRun(Instruction i) {
        return i.isCall() || i.op() == Op.NEW;
    }

    static boolean isRelated(CodeFlow flow, String type, String other) {
        return flow.program().isSubtype(type, other) || flow.program().isSubtype(other, type);
    }

    /// The field with the flag that a condition is, maybe through a getter. Null if it is something else.
    private @Nullable String flagIn(Method method, int condition, int depth) {
        var origin = flow.onlyOrigin(method, condition);
        if (origin == null || depth > MAX_CALLS) {
            return null;
        }
        if (origin.op() == Op.GET_FIELD) {
            return origin.symbol();
        }
        if (origin.op() == Op.CALL && origin.symbol().startsWith("java.util.concurrent.atomic.AtomicBoolean#")) {
            return GETTERS.contains(origin.name()) ? flagIn(method, origin.arg(0), depth + 1) : null;
        }
        var result = resultOf(method, origin);
        return result == null ? null : flagIn(result.method(), result.register(), depth + 1);
    }

    private record Result(Method method, int register) {}

    /// What a method of the program returns, or null if it has several ways to do so.
    private @Nullable Result resultOf(Method method, Instruction call) {
        var results = flow.functions().startedBy(method, call).stream()
                .flatMap(t -> t.code().stream()
                        .filter(i -> i.op() == Op.RETURN && !i.args().isEmpty())
                        .map(i -> new Result(t, i.arg(0))))
                .toList();
        return results.size() == 1 ? results.get(0) : null;
    }

    private boolean isStop(String field, boolean value) {
        return stops.computeIfAbsent(
                field + " " + value,
                k -> flow.program().methods().stream().anyMatch(m -> isStoppedIn(m, field, String.valueOf(value))));
    }

    private boolean isStoppedIn(Method method, String field, String value) {
        var after = new TreeSet<Integer>();
        for (var at = 0; at < method.code().size(); at++) {
            var written = written(method, method.code().get(at), field);
            var texts = written == Instruction.NONE ? null : flow.onlyOrigin(method, written);
            if (texts != null && texts.op() == Op.CONSTANT && texts.symbol().equals(value)) {
                after.add(at + 1);
            }
        }
        return !after.isEmpty()
                && reachable(method, List.copyOf(after)).stream()
                        .anyMatch(at -> interrupts(method, method.code().get(at), 0, new TreeSet<>()));
    }

    /// The register whose value an instruction puts into the field, or [Instruction#NONE].
    private int written(Method method, Instruction i, String field) {
        if (i.op() == Op.SET_FIELD) {
            return i.symbol().equals(field) ? CodeFlow.written(i) : Instruction.NONE;
        }
        var isSetter = i.op() == Op.CALL
                && SETTERS.contains(i.name())
                && flow.functions().origins(method, i.arg(0)).stream()
                        .anyMatch(o -> o.op() == Op.GET_FIELD && o.symbol().equals(field));
        return isSetter ? i.arg(i.args().size() - 1) : Instruction.NONE;
    }

    private boolean interrupts(Method method, Instruction call, int calls, Set<String> seen) {
        if (call.name().equals("shutdownNow") && call.op() == Op.CALL) {
            return true;
        }
        if (call.symbol().equals("java.lang.Thread#interrupt()")) {
            return flow.functions().origins(method, call.arg(0)).stream()
                    .noneMatch(o -> o.name().equals("currentThread"));
        }
        return calls < MAX_CALLS
                && flow.functions().startedBy(method, call).stream()
                        .filter(t -> seen.add(t.key()))
                        .anyMatch(t -> t.code().stream().anyMatch(i -> interrupts(t, i, calls + 1, seen)));
    }
}
