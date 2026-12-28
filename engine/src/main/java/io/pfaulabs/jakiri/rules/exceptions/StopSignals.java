package io.pfaulabs.jakiri.rules.exceptions;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.rules.exceptions.StoppableLoops.Handler;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;

/// Finds handlers of a request to stop that do not lose it: the thread ends there, or the request is made again.
@RequiredArgsConstructor
final class StopSignals {
    private static final String INTERRUPTED = "java.lang.InterruptedException";
    private static final String WAKEUP = "org.apache.kafka.common.errors.WakeupException";
    private static final String CONSUMER = "org.apache.kafka.clients.consumer.Consumer";
    private static final Set<String> STARTERS = Set.of("start", "unstarted", "startVirtualThread");
    private static final Set<String> QUESTIONS = Set.of("isInterrupted", "interrupted");
    private static final int MAX_CALLS = 2;

    private final CodeFlow flow;

    /// Whether the handler is in a function that is all that its thread runs, and nothing after it can be interrupted.
    boolean endsThread(CatchFact caught) {
        var handlers = StoppableLoops.startsOf(flow, caught);
        return !handlers.isEmpty()
                && handlers.stream().allMatch(h -> isThreadBody(h.method()) && nothingWaitsAfter(h, caught));
    }

    private boolean isThreadBody(Method method) {
        var around = method.isFunction() && method.enclosing() != null
                ? flow.program().method(method.enclosing())
                : null;
        if (around == null) {
            return false;
        }
        var functions = around.code().stream()
                .filter(i -> i.op() == Op.LAMBDA && i.symbol().equals(method.key()))
                .toList();
        return !functions.isEmpty()
                && functions.stream()
                        .allMatch(f -> around.code().stream()
                                .filter(i -> i.args().contains(f.to()))
                                .allMatch(StopSignals::startsThread));
    }

    private static boolean startsThread(Instruction i) {
        return i.op() == Op.NEW
                ? i.type().equals("java.lang.Thread")
                : i.isCall() && Keys.owner(i.symbol()).startsWith("java.lang.Thread") && STARTERS.contains(i.name());
    }

    private boolean nothingWaitsAfter(Handler handler, CatchFact caught) {
        var method = handler.method();
        return reachable(handler, i -> false).stream().map(method.code()::get).allMatch(i -> {
            // A `finally` may still count down a latch or release a lock.
            var isKnown = !StoppableLoops.isRun(i)
                    || isWithin(caught, i)
                    || Keys.owner(i.symbol()).startsWith("java.util.concurrent.");
            return isKnown && !noticesInterrupt(method, i, 0);
        });
    }

    private boolean noticesInterrupt(Method method, Instruction i, int calls) {
        if (!StoppableLoops.isRun(i)) {
            return false;
        }
        var owner = Keys.owner(i.symbol());
        return StoppableLoops.thrownBy(flow, i).stream().anyMatch(t -> StoppableLoops.isRelated(flow, t, INTERRUPTED))
                || (owner.equals("java.lang.Thread") && QUESTIONS.contains(i.name()))
                || (owner.equals("java.util.concurrent.locks.LockSupport")
                        && i.name().startsWith("park"))
                || (calls < MAX_CALLS
                        && flow.functions().startedBy(method, i).stream()
                                .anyMatch(t -> t.code().stream().anyMatch(c -> noticesInterrupt(t, c, calls + 1))));
    }

    /// Whether the handler of a Kafka `WakeupException` calls `wakeup()` again, so that the next poll throws it.
    boolean wakesAgain(CatchFact caught) {
        if (!caught.caughtTypes().equals(List.of(WAKEUP))) {
            return false;
        }
        var handlers = StoppableLoops.startsOf(flow, caught);
        return !handlers.isEmpty() && handlers.stream().allMatch(h -> alwaysWakes(h, caught));
    }

    private boolean alwaysWakes(Handler handler, CatchFact caught) {
        var method = handler.method();
        var consumers = consumersIn(handler);
        // Any of the consumers may have thrown the exception, so each one has to be woken.
        return consumers.isEmpty()
                ? alwaysCalls(handler, caught, this::isWakeup)
                : consumers.stream()
                        .allMatch(c -> alwaysCalls(handler, caught, i -> isWakeup(i) && isSame(method, c, i.arg(0))));
    }

    private boolean isWakeup(Instruction i) {
        return i.op() == Op.CALL && i.name().equals("wakeup") && flow.program().isSubtype(i.receiverType(), CONSUMER);
    }

    /// Whether the code cannot leave the handler without one of these calls.
    private boolean alwaysCalls(Handler handler, CatchFact caught, Predicate<Instruction> isCall) {
        return reachable(handler, isCall).stream()
                .map(handler.method().code()::get)
                .noneMatch(i -> i.op() == Op.RETURN || (StoppableLoops.isRun(i) && !isWithin(caught, i)));
    }

    /// The consumers that the code before the handler uses. None if they are behind a call.
    private Set<Integer> consumersIn(Handler handler) {
        var method = handler.method();
        var found = new TreeSet<Integer>();
        for (var region : method.regions()) {
            if (region.handler() == handler.at()) {
                method.code().subList(region.from(), region.to()).stream()
                        .filter(StoppableLoops::isRun)
                        .flatMap(i -> i.args().stream())
                        .filter(r -> flow.program().isSubtype(flow.typeOf(method, r), CONSUMER))
                        .forEach(found::add);
            }
        }
        return found;
    }

    /// Whether two registers hold the same object, as far as the names in the source say.
    private boolean isSame(Method method, int one, int other) {
        if (CodeFlow.copiesOf(method, one).contains(other)
                || CodeFlow.copiesOf(method, other).contains(one)) {
            return true;
        }
        var a = flow.onlyOrigin(method, one);
        var b = flow.onlyOrigin(method, other);
        return a != null
                && b != null
                && a.op() == b.op()
                && (a.op() == Op.GET_FIELD || (a.op() == Op.CALL && a.args().size() == 1))
                && a.symbol().equals(b.symbol())
                && a.args().size() == b.args().size()
                && (a.args().isEmpty() || isSame(method, a.arg(0), b.arg(0)));
    }

    private static boolean isWithin(CatchFact caught, Instruction i) {
        return caught.pos().startOffset() <= i.start()
                && i.start() < caught.pos().endOffset();
    }

    /// The instructions that can come after the start of a handler, up to those that end the search. Exceptions count
    /// if they are declared.
    private Set<Integer> reachable(Handler handler, Predicate<Instruction> isEnd) {
        var method = handler.method();
        var seen = new TreeSet<Integer>();
        var pending = new ArrayDeque<Integer>(List.of(handler.at()));
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (at < method.code().size() && !isEnd.test(method.code().get(at)) && seen.add(at)) {
                pending.addAll(StoppableLoops.following(method, at));
                var thrown = StoppableLoops.thrownBy(flow, method.code().get(at));
                pending.addAll(StoppableLoops.handlersOf(flow, method, at, thrown));
            }
        }
        return seen;
    }
}
