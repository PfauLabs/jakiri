package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports scheduled methods that wait for another server on the one thread that all of them share.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class BlockedSchedulerRule {
    private static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";
    /// Beans that replace the scheduler of Spring Boot.
    private static final Pattern OWN_SCHEDULER = Pattern.compile(".*(?:TaskScheduler|ScheduledExecutorService)");
    private static final Pattern MORE_THREADS =
            Pattern.compile("(?i)(?:.*scheduling\\.pool\\.size=(?!1$).*|.*threads\\.virtual\\.enabled=true)");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new BlockedSchedulerRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        if (check.hasMoreThreads(program)) {
            return findings;
        }
        Map<String, List<Method>> byModule = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            var entry = program.declsByKey.get(method.key());
            if (entry != null
                    && entry.decl().annotations().stream()
                            .anyMatch(a -> a.fqName().equals(SCHEDULED))
                    && entry.decl().annotations().stream()
                            .noneMatch(a -> a.simpleName().equals("Async"))) {
                byModule.computeIfAbsent(entry.unit().projectPath(), k -> new ArrayList<>())
                        .add(method);
            }
        }
        // More threads help all jobs of an application at once.
        for (var jobs : byModule.values()) {
            for (var job : jobs) {
                var way = check.flow.remote().way(job, Kind.SERVER);
                if (jobs.size() > 1 && !way.isEmpty()) {
                    findings.add(check.finding(job, way, jobs));
                    break;
                }
            }
        }
        return findings;
    }

    private boolean hasMoreThreads(Program program) {
        return program.facts.config().stream()
                        .anyMatch(e ->
                                MORE_THREADS.matcher(e.key() + "=" + e.value()).matches())
                || flow.program().methods().stream()
                        .anyMatch(m -> OWN_SCHEDULER.matcher(m.returnType()).matches())
                || flow.program().types().stream()
                        .anyMatch(t -> t.supertypes().stream().anyMatch(s -> s.endsWith(".SchedulingConfigurer")));
    }

    private Finding.Item finding(Method job, List<Caller> way, List<Method> jobs) {
        var other = jobs.get(0).equals(job) ? jobs.get(1) : jobs.get(0);
        var others = jobs.size() - 1;
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("Spring runs all `@Scheduled` methods on one thread, unless a setting says otherwise");
        evidence.add("`" + flow.nameOf(other) + "`" + flow.at(other)
                + (others > 1 ? " and " + (others - 1) + " more have to wait" : " has to wait"));
        return Finding.Item.builder()
                .rule(rule)
                .key(job.key())
                .message("while `" + flow.nameOf(job) + "` waits for another server, no other scheduled method runs")
                .pos(flow.posOf(way.get(0).method(), way.get(0).call()))
                .evidence(evidence)
                .fix(
                        "set `spring.task.scheduling.pool.size` to the number of these methods, or turn on virtual threads")
                .legitIf("the other methods can wait — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
