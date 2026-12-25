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
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/// Reports transactions that wait for another server while they hold a connection and their locks.
@UtilityClass
public final class CallInTransactionRule {
    /// Further away, the request mostly depends on a cache or a failure that the way says nothing about.
    private static final int MAX_CALLS = 4;

    static final Set<String> TRANSACTIONAL = Set.of(
            "org.springframework.transaction.annotation.Transactional",
            "jakarta.transaction.Transactional",
            "javax.transaction.Transactional");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        // A request that several transactions lead to is one thing to fix.
        Map<String, List<Caller>> byRequest = new TreeMap<>();
        for (var method : flow.reportableMethods()) {
            var annotation = method.isFunction() || method.name().startsWith("<")
                    ? null
                    : flow.components().annotation(method, TRANSACTIONAL);
            if (annotation == null || annotation.settings().stream().anyMatch(CallInTransactionRule::isNoTransaction)) {
                continue;
            }
            var way = flow.remote().way(method, Kind.SERVER);
            if (!way.isEmpty() && way.size() <= MAX_CALLS && !leaves(flow, way)) {
                var last = way.get(way.size() - 1);
                byRequest.merge(
                        last.method().key() + " " + last.call().start(),
                        way,
                        (known, other) -> other.size() < known.size() ? other : known);
            }
        }
        return byRequest.values().stream()
                .map(way -> finding(flow, rule, way.get(0).method(), way))
                .toList();
    }

    private static boolean isNoTransaction(String propagation) {
        return propagation.contains("NOT_SUPPORTED")
                || propagation.contains("NEVER")
                || propagation.contains("SUPPORTS");
    }

    /// Whether a method on the way runs without the transaction, or in another thread.
    private static boolean leaves(CodeFlow flow, List<Caller> way) {
        return way.stream().skip(1).anyMatch(step -> {
            if (step.method().code().stream()
                    .anyMatch(i -> i.symbol().contains("TransactionSynchronizationManager#"))) {
                // The method asks for itself whether there is a transaction.
                return true;
            }
            var declaration = flow.components().declaration(step.method().key());
            return declaration != null
                    && declaration.annotations().stream()
                            .anyMatch(a -> a.simpleName().equals("Async")
                                    || a.simpleName().equals("TransactionalEventListener")
                                    || a.settings().stream().anyMatch(CallInTransactionRule::isNoTransaction));
        });
    }

    private static Finding.Item finding(CodeFlow flow, Rules.Rule rule, Method method, List<Caller> way) {
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("the connection and the locked rows are taken until the other server answers");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("the transaction of `" + flow.nameOf(method) + "` waits for another server")
                .pos(flow.posOf(method, way.get(0).call()))
                .evidence(evidence)
                .fix("make the request before the transaction starts or after it has ended")
                .legitIf("the server is always fast and nothing else waits for the rows — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}
