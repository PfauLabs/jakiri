package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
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

/// Reports answers of HTTP servers whose text is used without a look at the status.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UncheckedStatusRule {
    private static final int MAX_CALLS = 2;
    private static final List<String> SENDS = List.of("java.net.http.HttpClient#send(", "okhttp3.Call#execute(");
    private static final Set<String> CHECKS = Set.of("code", "isSuccessful", "statusCode");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    /// What happens to an answer.
    ///
    /// @param isChecked whether something looks at the status, or may do so
    /// @param body the call that takes the text, or null
    private record Use(
            boolean isChecked,
            @Nullable Method method,
            @Nullable Instruction body) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UncheckedStatusRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL
                        && SENDS.stream().anyMatch(i.symbol()::startsWith)
                        && check.hasPlainHandler(method, i)) {
                    var use = check.use(method, i.to(), 0);
                    if (!use.isChecked() && use.method() != null && use.body() != null) {
                        findings.add(check.finding(method, i, use.method(), use.body()));
                    }
                }
            }
        }
        return findings;
    }

    /// Whether the body is read by one of the handlers of Java, which do not look at the status.
    private boolean hasPlainHandler(Method method, Instruction send) {
        if (send.args().size() < 3) {
            return true;
        }
        var handler = flow.onlyOrigin(method, send.arg(2));
        return handler != null && handler.symbol().startsWith("java.net.http.HttpResponse.BodyHandlers#");
    }

    private Use use(Method method, int answer, int depth) {
        var same = CodeFlow.copiesOf(method, answer);
        Use found = new Use(false, null, null);
        for (var i : method.code()) {
            int given = i.args().stream().filter(same::contains).findFirst().orElse(Instruction.NONE);
            if (given == Instruction.NONE || i.op() == Op.MOVE || i.op() == Op.CAST) {
                continue;
            }
            var isOwn = i.op() == Op.CALL && i.arg(0) == given;
            if (isOwn && CHECKS.contains(i.name())) {
                return new Use(true, null, null);
            }
            var next = isOwn
                    ? new Use(false, method, i.name().equals("body") ? i : null)
                    : i.op() == Op.RETURN ? inCallers(method, depth) : inTargets(i, given, depth);
            if (next.isChecked()) {
                return next;
            }
            found = found.body() == null ? next : found;
        }
        return found;
    }

    /// What the callers do. One of them that does not look is enough.
    private Use inCallers(Method method, int depth) {
        var uses = depth >= MAX_CALLS
                ? List.<Use>of()
                : flow.program().callers(method).stream()
                        .map(c -> use(c.method(), c.call().to(), depth + 1))
                        .toList();
        return uses.stream()
                .filter(u -> !u.isChecked() && u.body() != null)
                .findFirst()
                .orElse(new Use(true, null, null));
    }

    private Use inTargets(Instruction call, int answer, int depth) {
        var targets = call.isCall() && depth < MAX_CALLS ? flow.program().allTargets(call) : List.<Method>of();
        for (var target : targets) {
            for (var parameter = 0; parameter < target.parameters().size(); parameter++) {
                if (call.argumentFor(parameter) == answer) {
                    return use(target, target.parameters().get(parameter), depth + 1);
                }
            }
        }
        // `close` in the end of a `try` is no look, and what a library does is not known.
        return new Use(!call.name().equals("close"), null, null);
    }

    private Finding.Item finding(Method method, Instruction send, Method user, Instruction body) {
        return Finding.Item.builder()
                .rule(rule)
                .key(user.key())
                .message("an error of the server is taken for a normal answer, since nothing looks at the status")
                .pos(flow.posOf(user, body))
                .evidence(List.of(
                        flow.callName(send) + " throws nothing for 404 or 500" + flow.at(method, send),
                        flow.callName(body) + " then takes the text of the error page"))
                .fix("check `" + (send.symbol().startsWith("okhttp3") ? "isSuccessful()" : "statusCode()")
                        + "` before you use the body")
                .legitIf("errors have the same format — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
