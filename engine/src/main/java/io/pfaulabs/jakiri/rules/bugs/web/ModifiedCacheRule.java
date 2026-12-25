package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Effects;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports code that changes an object which a cache keeps for everybody.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ModifiedCacheRule {
    private static final Pattern SETTER = Pattern.compile("set[A-Z]\\w*");
    /// Caches that keep a copy of the bytes.
    private static final Pattern COPIES = Pattern.compile("(?i).*(?:redis|hazelcast|memcached).*");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new ModifiedCacheRule(program.flow(), rule);
        if (program.facts.config().stream()
                        .anyMatch(e -> e.key().endsWith("spring.cache.type")
                                && COPIES.matcher(e.value()).matches())
                || check.flow.program().methods().stream()
                        .anyMatch(m -> COPIES.matcher(m.returnType()).matches()
                                && m.returnType().contains("Cache"))) {
            return new ArrayList<>();
        }
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var seen = new TreeSet<String>();
            for (var i : method.code()) {
                var cached = i.op() == Op.CALL && i.arg(0) != method.self() ? check.cachedBy(i) : List.<Method>of();
                if (!cached.isEmpty() && seen.add(i.symbol())) {
                    check.checkResult(method, i, cached.get(0), findings);
                }
            }
        }
        return findings;
    }

    /// The cached method that the call runs, if any.
    private List<Method> cachedBy(Instruction call) {
        var targets = flow.program().allTargets(call);
        return targets.size() == 1 && flow.components().isCached(targets.get(0).key()) ? targets : List.of();
    }

    private void checkResult(Method method, Instruction call, Method cached, List<Finding.Item> findings) {
        var elements = Loop.in(method).stream()
                .filter(l -> Loop.isSame(method, l.collection(), call.to()))
                .map(Loop::element)
                .toList();
        for (var i : method.code()) {
            if (i.op() == Op.CALL && !i.args().isEmpty() && isChange(i)) {
                var isElement = elements.stream().anyMatch(e -> Loop.isSame(method, i.arg(0), e));
                if (isElement || Loop.isSame(method, i.arg(0), call.to())) {
                    findings.add(finding(method, call, cached, i));
                    return;
                }
            }
        }
    }

    private static boolean isChange(Instruction call) {
        return Effects.isCollectionChange(call)
                || (SETTER.matcher(call.name()).matches() && call.args().size() == 2);
    }

    private Finding.Item finding(Method method, Instruction call, Method cached, Instruction change) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + call.symbol())
                .message(flow.callName(change) + " changes the object in the cache, so everyone gets the changed one")
                .pos(flow.posOf(method, change))
                .evidence(List.of(
                        "the object comes from " + flow.callName(call) + flow.at(method, call),
                        "`" + flow.nameOf(cached) + "` is cached" + flow.at(cached)
                                + ", and a cache in memory hands out the same object each time"))
                .fix("make a copy and change that one")
                .legitIf("the cache keeps copies — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
