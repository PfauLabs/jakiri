package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Exceptions.Escape;
import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports transactions that keep the first half of their work when a checked exception ends them.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommitOnExceptionRule {
    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new CommitOnExceptionRule(program.flow(), rule);
        // Transactions that call each other all end with the same exception.
        Map<String, Finding.Item> byOrigin = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            if (method.isFunction() || method.name().startsWith("<")) {
                continue;
            }
            var annotation = check.flow.components().annotation(method, CallInTransactionRule.TRANSACTIONAL);
            if (annotation == null
                    || annotation.attrStrings().containsKey("rollbackForClassName")
                    || annotation.settings().stream().anyMatch(s -> s.startsWith("rollback"))) {
                continue;
            }
            for (var escape : check.flow.exceptions().of(method)) {
                var write = check.isChecked(escape.type()) ? check.writeBefore(method, escape) : null;
                if (write != null) {
                    var path = check.flow.exceptions().path(method, escape);
                    var origin = path.get(path.size() - 1);
                    byOrigin.putIfAbsent(
                            origin.method().key() + " " + origin.escape().at().start(),
                            check.finding(method, escape, write));
                    break;
                }
            }
        }
        return List.copyOf(byOrigin.values());
    }

    private boolean isChecked(String type) {
        return flow.program().isSubtype(type, "java.lang.Exception")
                && !flow.program().isSubtype(type, "java.lang.RuntimeException");
    }

    /// The way to a change of the database that is made before the exception, or null.
    private @Nullable List<Caller> writeBefore(Method method, Escape escape) {
        for (var i : method.code()) {
            if (i.start() >= escape.at().start()) {
                return null;
            }
            var way = flow.remote().way(method, Kind.DATABASE, i);
            if (Remote.isWrite(way.stream().skip(way.size() > 1 ? 1 : 0).toList())) {
                return way;
            }
        }
        return null;
    }

    private boolean isOnMethod(Method method) {
        var declaration = flow.components().declaration(method.key());
        return declaration != null
                && declaration.annotations().stream()
                        .anyMatch(a -> a.fqName().equals("org.springframework.transaction.annotation.Transactional")
                                && a.settings().isEmpty()
                                && a.attrStrings().isEmpty());
    }

    private Finding.Item finding(Method method, Escape escape, List<Caller> write) {
        var type = Program.simpleName(escape.type());
        var evidence = new ArrayList<>(flow.describeCalls(write));
        evidence.addAll(flow.describe(flow.exceptions().path(method, escape)));
        evidence.add("a transaction only rolls back for a `RuntimeException` or an `Error`, unless it says otherwise");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("if `" + type + "` ends `" + flow.nameOf(method)
                        + "`, the transaction still commits what was written before")
                .pos(flow.posOf(method, escape.at()))
                .evidence(evidence)
                .fix("add `rollbackFor = " + type + ".class`, or throw an unchecked exception")
                .autofix(
                        isOnMethod(method)
                                ? Finding.Rewrite.of(
                                        flow.posOf(method, method.start(), method.end()),
                                        "@Transactional(?![\\w.(])",
                                        "@Transactional(rollbackFor = Exception.class)")
                                : null)
                .legitIf("what was written before has to stay — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
