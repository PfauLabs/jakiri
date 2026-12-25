package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Exceptions;
import io.pfaulabs.deslop.jvm.flow.Exceptions.Step;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** Reports periodic tasks that an exception stops for good, because the scheduler drops a task that fails. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnprotectedScheduleRule {
    /** On a longer way than this, something tends to keep the exception from ever coming up. */
    private static final int MAX_STEPS = 6;

    /** Exceptions that tell a task to stop. */
    private static final Pattern END = Pattern.compile("Shutdown|Cancel|Interrupt|Closed|Stop");

    private static final String RUN = "java.lang.Runnable#run()";

    /** What the scheduler does after a task has thrown, by the method that takes the task. */
    private static final Map<String, String> SCHEDULERS = Map.of(
            "scheduleAtFixedRate(java.lang.Runnable,long,long,java.util.concurrent.TimeUnit)",
            "`scheduleAtFixedRate` never runs a task again once it has thrown, and says nothing",
            "scheduleWithFixedDelay(java.lang.Runnable,long,long,java.util.concurrent.TimeUnit)",
            "`scheduleWithFixedDelay` never runs a task again once it has thrown, and says nothing",
            "schedule(java.util.TimerTask,long,long)",
            "a `Timer` stops with all its tasks once one of them has thrown",
            "scheduleAtFixedRate(java.util.TimerTask,long,long)",
            "a `Timer` stops with all its tasks once one of them has thrown");

    /** A parameter that a method hands to a scheduler. */
    private record Handover(Method method, int parameter, String effect) {}

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final List<Finding.Item> findings = new ArrayList<>();
    private final OccurrenceCounter occurrences = new OccurrenceCounter();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnprotectedScheduleRule(program.flow(), rule);
        check.run();
        return check.findings;
    }

    private void run() {
        var handovers = new ArrayDeque<Handover>();
        for (var method : flow.program().methods()) {
            for (var call : method.code()) {
                var effect = call.isCall()
                        ? SCHEDULERS.get(call.symbol().substring(call.symbol().indexOf('#') + 1))
                        : null;
                if (effect != null) {
                    schedule(method, call, call.arg(1), effect, handovers);
                }
            }
        }
        // Methods that only pass a task on to a scheduler, and those that call them.
        var seen = new HashSet<String>();
        while (!handovers.isEmpty()) {
            var handover = handovers.remove();
            if (!seen.add(handover.method().key() + handover.parameter())) {
                continue;
            }
            for (var caller : flow.program().callers(handover.method())) {
                schedule(
                        caller.method(),
                        caller.call(),
                        caller.call().argumentFor(handover.parameter()),
                        handover.effect(),
                        handovers);
            }
        }
    }

    private void schedule(
            Method method, Instruction call, int register, String effect, ArrayDeque<Handover> handovers) {
        var parameter = method.parameters().indexOf(register);
        if (parameter > 0 || (parameter == 0 && !method.hasReceiver())) {
            handovers.add(new Handover(method, parameter, effect));
        }
        if (!flow.isReportable(method)) {
            return;
        }
        for (var task : flow.functions().codeOf(method, register, RUN)) {
            flow.exceptions().of(task).stream()
                    .map(escape -> flow.exceptions().path(task, escape))
                    .filter(UnprotectedScheduleRule::isLikely)
                    .min(Comparator.comparingInt(List<Step>::size))
                    .ifPresent(path -> report(method, call, path, effect));
        }
    }

    /** Whether the world outside of the program can cause the exception: a broken connection, a full disk. */
    private static boolean isLikely(List<Step> path) {
        if (path.size() > MAX_STEPS
                || END.matcher(Program.simpleName(path.getFirst().escape().type()))
                        .find()) {
            return false;
        }
        var origin = path.getLast().escape();
        return switch (origin.reason()) {
            case LIBRARY -> Exceptions.isFromOutside(origin.type());
            case TRANSLATED -> origin.causes().stream().anyMatch(Exceptions::isFromOutside);
            case THROWN, CALLED -> false;
        };
    }

    private void report(Method method, Instruction call, List<Step> path, String effect) {
        var type = path.getFirst().escape().type();
        var evidence = new ArrayList<String>();
        evidence.add(effect);
        evidence.addAll(flow.describe(path));
        findings.add(Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + type))
                .message("one `" + Program.simpleName(type) + "` stops this periodic task for good")
                .pos(flow.posOf(method, call))
                .evidence(evidence)
                .fix("catch and log exceptions inside the task, so that the next run still happens")
                .legitIf("the task is meant to stop at its first failure — suppress with `" + rule.suppression() + "`")
                .build());
    }
}
