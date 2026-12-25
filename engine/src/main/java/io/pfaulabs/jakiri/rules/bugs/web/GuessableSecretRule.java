package io.pfaulabs.jakiri.rules.bugs.web;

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
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports codes and tokens made with `Random`, whose next values can be worked out from a few of them.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class GuessableSecretRule {
    private static final Pattern RANDOM = Pattern.compile(
            "java\\.util\\.Random#next.*|java\\.lang\\.Math#random\\(.*|java\\.util\\.concurrent\\.ThreadLocalRandom#next.*"
                    + "|org\\.apache\\.commons\\.lang3\\.RandomStringUtils#random.*");

    private static final Pattern SECRET = Pattern.compile(
            "(?:.*(?:[pP]assword|[sS]ecret|[oO]tp|[aA]uthCode|[vV]erif(?:y|ication)Code|[rR]esetCode|[iI]nviteCode"
                    + "|[aA]ccessToken|[rR]esetToken|[sS]essionId|[aA]piKey|[sS]alt|[nN]once|[cC]aptcha))|token|.*[a-z]Token");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new GuessableSecretRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.isCall() && RANDOM.matcher(i.symbol()).matches() && !check.isSecure(method, i)) {
                    var secret = check.secretMadeOf(method, i);
                    if (secret != null) {
                        findings.add(check.finding(method, i, secret));
                        break;
                    }
                }
            }
        }
        return findings;
    }

    /// A `SecureRandom` in a variable of the type `Random`.
    private boolean isSecure(Method method, Instruction call) {
        return call.op() == Op.CALL
                && flow.functions().origins(method, call.arg(0)).stream()
                        .anyMatch(o -> o.type().equals("java.security.SecureRandom")
                                || flow.functions().writtenTo(o.symbol()).stream()
                                        .anyMatch(w -> w.type().equals("java.security.SecureRandom")));
    }

    /// The name of what the random value becomes a part of, if that has to be secret.
    private @Nullable String secretMadeOf(Method method, Instruction call) {
        var made = Loop.dependents(method, call.to(), 0, method.code().size());
        // `text.append(digit)` changes the builder rather than makes a new value.
        for (var i : method.code()) {
            if (i.op() == Op.CALL && i.name().equals("append") && made.contains(i.arg(1))) {
                for (var builder : flow.functions().origins(method, i.arg(0))) {
                    made.addAll(Loop.dependents(
                            method, builder.to(), 0, method.code().size()));
                }
            }
        }
        for (var local : method.locals()) {
            if (made.contains(local.register()) && SECRET.matcher(local.name()).matches()) {
                return local.name();
            }
        }
        var isReturned = method.code().stream()
                .anyMatch(i -> i.op() == Op.RETURN && !i.args().isEmpty() && made.contains(i.arg(0)));
        return isReturned && SECRET.matcher(method.name()).matches() ? method.name() : null;
    }

    private Finding.Item finding(Method method, Instruction call, String secret) {
        var receiver = call.op() == Op.CALL ? flow.onlyOrigin(method, call.arg(0)) : null;
        var maker = receiver != null && receiver.op() == Op.NEW ? receiver : null;
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + secret + "` can be guessed, since " + flow.callName(call) + " is predictable")
                .pos(flow.posOf(method, call))
                .evidence(List.of("someone who has seen a few values can work out the next ones"))
                .fix("use `java.security.SecureRandom`")
                .autofix(
                        maker == null
                                        || !maker.type().equals("java.util.Random")
                                        || !maker.args().isEmpty()
                                ? null
                                : new Finding.Rewrite(
                                        List.of(new Finding.Change(
                                                flow.posOf(method, maker), "\\bRandom(?=\\s*\\()", "SecureRandom")),
                                        List.of("java.security.SecureRandom")))
                .legitIf("nothing is protected by the value — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
