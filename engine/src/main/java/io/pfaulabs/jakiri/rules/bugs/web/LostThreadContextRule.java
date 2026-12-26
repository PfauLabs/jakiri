package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports tasks for another thread that ask for something only the thread of the request has.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LostThreadContextRule {
    /// Calls that read what a framework keeps for the current thread, and what sets it.
    private static final List<List<String>> CONTEXTS = List.of(
            List.of(
                    "org.springframework.security.core.context.SecurityContextHolder#getContext(",
                    "org.springframework.security.core.context.SecurityContextHolder#setContext("),
            List.of(
                    "org.springframework.web.context.request.RequestContextHolder#getRequestAttributes(",
                    "org.springframework.web.context.request.RequestContextHolder#setRequestAttributes("),
            List.of(
                    "org.springframework.web.context.request.RequestContextHolder#currentRequestAttributes(",
                    "org.springframework.web.context.request.RequestContextHolder#setRequestAttributes("));

    private static final String THREAD_LOCAL = "java.lang.ThreadLocal";
    private static final int MAX_CALLS = 5;

    /// Wrappers that carry the context to the other thread.
    private static final Set<String> CARRIERS = Set.of(
            "DelegatingSecurityContextExecutor",
            "DelegatingSecurityContextExecutorService",
            "DelegatingSecurityContextAsyncTaskExecutor",
            "DelegatingSecurityContextRunnable",
            "ContextExecutorService",
            "ContextSnapshotFactory",
            "TaskDecorator",
            "ContextPropagatingTaskDecorator",
            "TtlRunnable",
            "TtlExecutors");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final OccurrenceCounter occurrences = new OccurrenceCounter();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LostThreadContextRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        if (check.flow.program().types().stream().anyMatch(t -> CARRIERS.contains(Program.simpleName(t.name())))) {
            return findings;
        }
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().has(method.key(), a -> a.simpleName().equals("Async"))) {
                check.add(method, null, findings);
            }
            for (var i : method.code()) {
                if (isHandOver(i)) {
                    check.flow
                            .functions()
                            .givenTo(method, i)
                            .forEach(task -> check.add(task, new Caller(method, i), findings));
                }
            }
        }
        return findings;
    }

    /// Whether the call runs its function in another thread.
    private static boolean isHandOver(Instruction call) {
        var owner = Keys.owner(call.symbol());
        var name = call.name();
        return (call.isCall() || call.op() == Op.NEW)
                && (((owner.endsWith("Executor") || owner.endsWith("ExecutorService"))
                                && (name.equals("execute") || name.equals("submit")))
                        || (owner.equals("java.util.concurrent.CompletableFuture")
                                && (name.equals("runAsync") || name.equals("supplyAsync")))
                        || owner.equals("java.lang.Thread"));
    }

    private void add(Method task, @Nullable Caller start, List<Finding.Item> findings) {
        var way = wayToContext(task);
        if (!way.isEmpty()) {
            findings.add(finding(task, start, way));
        }
    }

    /// The calls from the task to one that reads the context, or an empty list.
    private List<Caller> wayToContext(Method task) {
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<Step>();
        var reads = new ArrayList<List<Caller>>();
        var calls = new TreeSet<String>();
        pending.add(new Step(List.of(), Set.of()));
        while (!pending.isEmpty()) {
            var step = pending.remove();
            var way = step.way();
            var methods = way.isEmpty()
                    ? List.of(task)
                    : flow.functions()
                            .startedBy(
                                    way.get(way.size() - 1).method(),
                                    way.get(way.size() - 1).call());
            for (var method : methods) {
                var given = way.isEmpty() ? Set.<Integer>of() : given(step, method);
                if (!seen.add(method.key() + " " + given)) {
                    continue;
                }
                var notNull = CodeFlow.notNull(method, given);
                // `if (user == null)` does not run for a task that brings a user along.
                for (var at : flow.reachableWith(method, notNull)) {
                    var i = method.code().get(at);
                    if (!i.isCall() && i.op() != Op.NEW) {
                        continue;
                    }
                    var next = Stream.concat(way.stream(), Stream.of(new Caller(method, i)))
                            .toList();
                    calls.add(i.symbol());
                    if (i.isCall() && settersOf(method, i) != null) {
                        reads.add(next);
                    } else if (next.size() < MAX_CALLS) {
                        pending.add(new Step(next, notNull));
                    }
                }
            }
        }
        return reads.stream()
                .filter(way -> !isSetIn(calls, way.get(way.size() - 1)))
                .findFirst()
                .orElse(List.of());
    }

    /// The parameters of a method for which a call passes something that is not null.
    private static Set<Integer> given(Step step, Method method) {
        var last = step.way().get(step.way().size() - 1);
        var result = new TreeSet<Integer>();
        for (var index = 0; index < method.parameters().size() && !method.isFunction(); index++) {
            if (step.notNull().contains(last.call().argumentFor(index))) {
                result.add(method.parameters().get(index));
            }
        }
        return result;
    }

    /// @param notNull the registers of the last method that never hold null
    private record Step(List<Caller> way, Set<Integer> notNull) {}

    /// What would set the context that a call reads, or null if the call reads none.
    private @Nullable String settersOf(Method method, Instruction call) {
        for (var context : CONTEXTS) {
            if (call.symbol().startsWith(context.get(0))) {
                return context.get(1);
            }
        }
        if (call.op() == Op.CALL && call.symbol().equals(THREAD_LOCAL + "#get()")) {
            var field = flow.onlyOrigin(method, call.arg(0));
            // One with an initial value serves each thread on its own.
            var isPlain = field != null
                    && field.op() == Op.GET_FIELD
                    && field.args().isEmpty()
                    && !flow.functions().writtenTo(field.symbol()).isEmpty()
                    && flow.functions().writtenTo(field.symbol()).stream()
                            .allMatch(w -> w.op() == Op.NEW && w.type().equals(THREAD_LOCAL));
            return isPlain ? THREAD_LOCAL + "#set(" : null;
        }
        return null;
    }

    private boolean isSetIn(Set<String> calls, Caller read) {
        var setter = settersOf(read.method(), read.call());
        return setter == null || calls.stream().anyMatch(c -> c.startsWith(setter));
    }

    private Finding.Item finding(Method task, @Nullable Caller start, List<Caller> way) {
        var read = way.get(way.size() - 1);
        var evidence = new ArrayList<String>();
        evidence.add(
                start == null
                        ? "`@Async` runs `" + flow.nameOf(task) + "` in another thread" + flow.at(task)
                        : flow.callName(start.call()) + " runs the task in another thread"
                                + flow.at(start.method(), start.call()));
        evidence.addAll(flow.describeCalls(way));
        var where = start == null ? way.get(0) : start;
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey((start == null ? task : start.method()).key() + "#"
                        + read.call().symbol()))
                .message("this runs in another thread, where " + flow.callName(read.call())
                        + " does not have the data of the request")
                .pos(flow.posOf(where.method(), where.call()))
                .evidence(evidence)
                .fix("read the value before the hand-over and pass it to the task")
                .legitIf("something carries the context over — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
