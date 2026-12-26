package io.pfaulabs.jakiri.rules;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import java.util.ArrayDeque;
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
    private static final int MAX_CALLS = 2;

    private final CodeFlow flow;
    /// Whether something writes a value into a field and then interrupts a thread, by both.
    private final Map<String, Boolean> stops = new TreeMap<>();

    /// Whether a loop goes on after the exception and asks its flag.
    boolean isAround(CatchFact caught) {
        return flow.program().methods().stream()
                .filter(m -> m.file().equals(caught.pos().file()))
                .anyMatch(m -> isLoopAround(m, caught));
    }

    private boolean isLoopAround(Method method, CatchFact caught) {
        for (var region : method.regions()) {
            var handler = method.code().get(region.handler());
            if (region.types().contains("java.lang.InterruptedException")
                    && caught.pos().startOffset() <= handler.start()
                    && handler.start() < caught.pos().endOffset()) {
                return isInLoop(method, region.from(), region.handler(), 0);
            }
        }
        return false;
    }

    /// @param before what the loop comes back to
    /// @param after where the code goes on
    private boolean isInLoop(Method method, int before, int after, int calls) {
        var round = reachable(method, List.of(after), Instruction.NONE);
        if (round.contains(before)) {
            return round.stream().anyMatch(at -> isExit(method, at, before, after));
        }
        // `while (isActive) pause();`
        var callers = flow.program().callers(method);
        return calls < MAX_CALLS
                && !callers.isEmpty()
                && callers.stream().allMatch(c -> {
                    var at = c.method().code().indexOf(c.call());
                    return isInLoop(c.method(), at, at + 1, calls + 1);
                });
    }

    /// Whether each round asks a flag here, and the value that stops the thread leads out of the loop.
    private boolean isExit(Method method, int at, int before, int after) {
        var jump = method.code().get(at);
        if (jump.op() != Op.JUMP_IF || reachable(method, List.of(after), at).contains(before)) {
            return false;
        }
        var flag = flagIn(method, jump.arg(0), 0);
        return flag != null
                && ((isWayOut(method, jump.target(), before) && isStop(flag, true))
                        || (isWayOut(method, at + 1, before) && isStop(flag, false)));
    }

    private static boolean isWayOut(Method method, int next, int before) {
        return !reachable(method, List.of(next), Instruction.NONE).contains(before);
    }

    /// The instructions that can come after some others without the one to leave out.
    private static Set<Integer> reachable(Method method, List<Integer> from, int without) {
        var seen = new TreeSet<Integer>();
        var pending = new ArrayDeque<>(from);
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (at == without || at >= method.code().size() || !seen.add(at)) {
                continue;
            }
            var i = method.code().get(at);
            if (i.op() != Op.JUMP && i.op() != Op.RETURN && i.op() != Op.THROW) {
                pending.add(at + 1);
            }
            if (i.target() != Instruction.NONE) {
                pending.add(i.target());
            }
        }
        return seen;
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
                && reachable(method, List.copyOf(after), Instruction.NONE).stream()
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
