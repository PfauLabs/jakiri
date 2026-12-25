package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports the use of a lazy JPA relation in code without a session, such as a scheduled task.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LazyOutsideTransactionRule {
    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final LazyRelations relations;
    private final Map<String, Finding.Item> findings = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LazyOutsideTransactionRule(
                program, program.flow(), rule, new LazyRelations(program, program.flow()));
        if (check.hasSetting("enable_lazy_load_no_trans", "true")) {
            return List.of();
        }
        var isOpenInView = !check.hasSetting("spring.jpa.open-in-view", "false");
        for (var method : check.flow.reportableMethods()) {
            if (Transactions.isBackground(check.flow, method)
                    || (!isOpenInView && Transactions.isHandler(check.flow, method))) {
                Transactions.visitWithout(check.flow, method, visit -> check.checkMethod(method, visit));
            }
        }
        return List.copyOf(check.findings.values());
    }

    private boolean hasSetting(String key, String value) {
        return program.facts.config().stream()
                .anyMatch(e -> e.key().endsWith(key) && e.value().equalsIgnoreCase(value));
    }

    private void checkMethod(Method start, Transactions.Visit visit) {
        var method = visit.method();
        for (var i : method.code()) {
            var relation = relations.of(i);
            if (relation != null && LazyRelations.isUsed(method, i, relation)) {
                var query = relations.queryFor(method, i.arg(0), relation);
                if (query != null && !relations.fetches(query.call(), relation)) {
                    findings.putIfAbsent(
                            method.key() + "#" + relation.key(), finding(start, visit, i, relation, query));
                }
            }
        }
    }

    private Finding.Item finding(
            Method start, Transactions.Visit visit, Instruction getter, DeclFact relation, Caller query) {
        var method = visit.method();
        var evidence = new ArrayList<String>();
        evidence.add("`" + flow.nameOf(start) + "` starts without a transaction" + flow.at(start));
        evidence.addAll(flow.describeCalls(visit.way()));
        evidence.add("the session of " + flow.callName(query.call()) + " is closed when it returns"
                + flow.at(query.method(), query.call()));
        evidence.add("the relation is lazy (" + relation.pos().location() + ")");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + relation.key())
                .message("`" + relation.name()
                        + "` is not loaded and there is no session, so this throws `LazyInitializationException`")
                .pos(flow.posOf(method, getter))
                .evidence(evidence)
                .fix("load it with the query (`join fetch` or `@EntityGraph`), or put `@Transactional` on the method")
                .legitIf("a caller opens a transaction in another way — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
