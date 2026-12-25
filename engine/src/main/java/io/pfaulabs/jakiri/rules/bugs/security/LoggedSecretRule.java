package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports passwords and keys that end up in the log.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LoggedSecretRule {
    private static final Set<String> LEVELS =
            Set.of("trace", "debug", "info", "warn", "error", "fatal", "println", "printf");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LoggedSecretRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                var secret = isLogCall(i) ? secretIn(method, i) : null;
                if (secret != null) {
                    findings.add(check.finding(method, i, secret, occurrences));
                }
            }
        }
        return findings;
    }

    private static boolean isLogCall(Instruction call) {
        return call.op() == Op.CALL
                && LEVELS.contains(call.name())
                && (call.symbol().startsWith("org.slf4j.Logger#")
                        || call.symbol().startsWith("org.apache.logging.log4j.Logger#")
                        || call.symbol().startsWith("java.io.PrintStream#"));
    }

    /// The name of a value with a secret that becomes a part of the message, or null.
    private static @Nullable String secretIn(Method method, Instruction call) {
        var pending = new ArrayDeque<>(call.args().subList(1, call.args().size()));
        var seen = new TreeSet<Integer>();
        while (!pending.isEmpty()) {
            int register = pending.remove();
            if (!seen.add(register)) {
                continue;
            }
            for (var local : method.locals()) {
                if (local.register() == register && isSecret(local.name(), local.type())) {
                    return local.name();
                }
            }
            for (var i : method.code()) {
                if (i.op() == Op.SET_ELEMENT && i.arg(0) == register) {
                    pending.add(i.arg(2));
                }
                if (i.to() != register) {
                    continue;
                }
                if ((i.op() == Op.GET_FIELD || (i.op() == Op.CALL && i.args().size() == 1))
                        && isSecret(CodeFlow.memberName(i.name()), i.type())) {
                    return CodeFlow.memberName(i.name());
                }
                if (i.op() == Op.MOVE
                        || i.op() == Op.CAST
                        || (i.op() == Op.BINARY && i.symbol().equals("+"))) {
                    pending.addAll(i.args());
                }
            }
        }
        return null;
    }

    private static boolean isSecret(String name, String type) {
        return type.equals("java.lang.String") && SecretNames.isSecret(name);
    }

    private Finding.Item finding(Method method, Instruction call, String secret, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + secret))
                .message("this writes `" + secret + "` to the log")
                .pos(flow.posOf(method, call))
                .evidence(List.of("logs are kept for long, and many people and tools can read them"))
                .fix("leave the value out, or log only whether there is one")
                .legitIf("the value is no secret in spite of its name — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
