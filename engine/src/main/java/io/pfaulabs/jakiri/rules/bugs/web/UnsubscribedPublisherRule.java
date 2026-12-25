package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports reactive work that never starts, since nothing subscribes to it.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnsubscribedPublisherRule {
    private static final Set<String> PUBLISHERS = Set.of(
            "io.reactivex.Completable",
            "io.reactivex.Single",
            "io.reactivex.rxjava3.core.Completable",
            "io.reactivex.rxjava3.core.Single",
            "io.smallrye.mutiny.Multi",
            "io.smallrye.mutiny.Uni",
            "reactor.core.publisher.Flux",
            "reactor.core.publisher.Mono");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnsubscribedPublisherRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                if (i.isCall()
                        && PUBLISHERS.contains(i.type())
                        && method.code().stream().noneMatch(use -> use.args().contains(i.to()))) {
                    findings.add(check.finding(method, i, occurrences));
                }
            }
        }
        return findings;
    }

    private Finding.Item finding(Method method, Instruction call, OccurrenceCounter occurrences) {
        var type = "`" + Program.simpleName(call.type()) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("this " + type + " never runs, since nothing subscribes to it")
                .pos(flow.posOf(method, call))
                .evidence(List.of("a " + type + " only describes the work, and " + flow.callName(call)
                        + " returns one that nobody uses"))
                .fix("make it a part of the returned " + type + " with `then` or `flatMap`, or call `subscribe()`")
                .legitIf("the call does its work before it returns — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
