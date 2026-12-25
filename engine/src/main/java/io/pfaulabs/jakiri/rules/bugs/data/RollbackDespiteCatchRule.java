package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Region;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports exceptions that the code catches and goes on, although they have already doomed the transaction.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class RollbackDespiteCatchRule {
    private static final String UNCHECKED = "java.lang.RuntimeException";
    private static final Set<String> BROAD = Set.of(UNCHECKED, "java.lang.Exception", "java.lang.Throwable");
    /// Methods of a repository that have a transaction of their own and can fail in the database.
    private static final Set<String> REPOSITORY_CHANGES =
            Set.of("save", "saveAll", "saveAndFlush", "saveAllAndFlush", "delete", "deleteAll", "deleteById");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    /// Why a call dooms the transaction around it.
    private record Doom(String reason, String exception) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new RollbackDespiteCatchRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var finding = method.regions().isEmpty() ? null : check.checkMethod(method);
            if (finding != null) {
                findings.add(finding);
            }
        }
        return findings;
    }

    private Finding.@Nullable Item checkMethod(Method method) {
        for (var at = 0; at < method.code().size(); at++) {
            var call = method.code().get(at);
            if (call.op() != Op.CALL || call.arg(0) == method.self()) {
                continue;
            }
            for (var region : method.handlersAt(at)) {
                var doom = goesOn(method, region) ? doom(method, call, region) : null;
                var transaction = doom == null ? null : Transactions.around(flow, method);
                if (doom != null && transaction != null) {
                    return finding(method, call, region, doom, transaction);
                }
            }
        }
        return null;
    }

    /// Whether the method can end as if nothing had happened after the exception was caught.
    private static boolean goesOn(Method method, Region region) {
        return !region.types().isEmpty()
                && method.canReturnFrom(region.handler())
                && method.code().stream().noneMatch(i -> i.name().equals("setRollbackOnly"));
    }

    private @Nullable Doom doom(Method method, Instruction call, Region region) {
        if (REPOSITORY_CHANGES.contains(call.name()) && Transactions.isJpa(program, flow, call.receiverType())) {
            // `catch (Exception e)` is often there for something else in the block.
            var isAlone = method.code().subList(region.from(), region.to()).stream()
                    .noneMatch(i -> i.isCall() && !i.equals(call) && !i.symbol().startsWith("java."));
            var caught = region.types().stream()
                    .filter(t -> t.startsWith("org.springframework.dao.") || (isAlone && BROAD.contains(t)))
                    .findFirst();
            return caught.map(type ->
                            new Doom(CodeFlow.shortName(call.symbol()) + "` of Spring Data has `@Transactional", type))
                    .orElse(null);
        }
        var targets = flow.program().allTargets(call);
        if (targets.size() != 1) {
            return null;
        }
        var target = targets.get(0);
        if (!Transactions.isTransactional(flow, target)
                || AfterCommitWriteRule.leaves(flow, target)
                || flow.components().has(target.key(), a -> hasOtherRules(a.settings()))
                || flow.components().has(target.owner(), a -> hasOtherRules(a.settings()))) {
            return null;
        }
        for (var escape : flow.exceptions().of(target)) {
            if (flow.program().isSubtype(escape.type(), UNCHECKED)
                    && region.types().stream().anyMatch(caught -> flow.program().isSubtype(escape.type(), caught))) {
                return new Doom(flow.nameOf(target) + "` has `@Transactional", escape.type());
            }
        }
        return null;
    }

    private static boolean hasOtherRules(List<String> settings) {
        return settings.stream().anyMatch(s -> s.startsWith("noRollbackFor") || s.startsWith("dontRollbackOn"));
    }

    private Finding.Item finding(Method method, Instruction call, Region region, Doom doom, Method transaction) {
        var type = Program.simpleName(doom.exception());
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + call.symbol())
                .message("catching `" + type + "` here does not save the transaction, which fails when it commits")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        "`" + doom.reason() + "`, so the exception marks the transaction for a rollback on its way out",
                        "it is the transaction of `" + flow.nameOf(transaction) + "`" + flow.at(transaction),
                        "`" + flow.nameOf(method) + "` goes on"
                                + flow.at(method, method.code().get(region.handler()))
                                + ", and the commit then throws `UnexpectedRollbackException`"))
                .fix("check for the case before the call, or give the called method `Propagation.REQUIRES_NEW`")
                .legitIf("the whole transaction is meant to fail — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
