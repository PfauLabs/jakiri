package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/// Reports changes of the database that run right after a commit, in a transaction that is already over.
@UtilityClass
public final class AfterCommitWriteRule {
    private static final String LISTENER = "org.springframework.transaction.event.TransactionalEventListener";
    private static final Pattern OTHER_STORES =
            Pattern.compile(".*\\.(?:mongodb|redis|elasticsearch|cassandra|neo4j|r2dbc|jdbc)\\..*");
    private static final String CALLBACK =
            "org.springframework.transaction.support.TransactionSynchronization#afterCom";

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            if (!runsAfterCommit(flow, method) || leaves(flow, method.key()) || leaves(flow, method.owner())) {
                continue;
            }
            method.code().stream()
                    .map(i -> flow.remote().way(method, Kind.DATABASE, i))
                    .filter(way -> !way.isEmpty()
                            && Remote.isWrite(way.subList(way.size() - 1, way.size()))
                            && isJpa(program, flow, way.get(way.size() - 1))
                            && way.stream()
                                    .skip(1)
                                    .noneMatch(step -> leaves(
                                                    flow, step.method().key())
                                            || leaves(flow, step.method().owner())))
                    .findFirst()
                    .ifPresent(way -> findings.add(finding(flow, rule, method, way)));
        }
        return findings;
    }

    private static boolean runsAfterCommit(CodeFlow flow, Method method) {
        return method.overrides().stream().anyMatch(o -> o.startsWith(CALLBACK))
                || flow.components()
                        .has(
                                method.key(),
                                a -> a.fqName().equals(LISTENER)
                                        && a.settings().stream().noneMatch(s -> s.contains("BEFORE_COMMIT")));
    }

    /// Whether the method or class gets a transaction of its own, or another thread.
    private static boolean leaves(CodeFlow flow, String declaration) {
        return flow.components().has(declaration, AfterCommitWriteRule::leaves);
    }

    private static boolean leaves(AnnotationFact annotation) {
        return annotation.simpleName().equals("Async")
                || annotation.settings().stream()
                        .anyMatch(s -> s.contains("REQUIRES_NEW") || s.contains("NOT_SUPPORTED"));
    }

    /// Whether the write goes through JPA, which only sends it with a commit. A plain JDBC connection happens to
    /// commit it when it goes back to the pool.
    private static boolean isJpa(Program program, CodeFlow flow, Caller last) {
        var receiver = last.call().detail().isEmpty()
                ? Keys.owner(last.call().symbol())
                : last.call().detail();
        if (receiver.contains(".persistence.EntityManager")) {
            return true;
        }
        var types = flow.program().supertypes(receiver);
        return types.contains("org.springframework.data.repository.Repository")
                && types.stream().noneMatch(t -> OTHER_STORES.matcher(t).matches())
                && program.prodDecls.stream()
                        .flatMap(d -> d.decl().annotations().stream())
                        .anyMatch(a -> a.fqName().endsWith(".persistence.Entity"));
    }

    private static Finding.Item finding(CodeFlow flow, Rules.Rule rule, Method method, List<Caller> way) {
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("the transaction is over when `" + flow.nameOf(method)
                + "` runs, but JPA still joins it, and no commit comes anymore");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + flow.nameOf(method) + "` changes the database after the commit, and the change is lost")
                .pos(flow.posOf(method, way.get(0).call()))
                .evidence(evidence)
                .fix("put `@Transactional(propagation = Propagation.REQUIRES_NEW)` on the method that writes")
                .legitIf("the write does not need a transaction — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
