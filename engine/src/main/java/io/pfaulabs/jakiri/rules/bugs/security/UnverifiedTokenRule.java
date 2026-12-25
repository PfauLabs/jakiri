package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports tokens from a request whose content the program believes without a look at the signature.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnverifiedTokenRule {
    private static final List<String> READS = List.of(
            "com.auth0.jwt.JWT#decode(",
            "com.nimbusds.jwt.JWTParser#parse(",
            "com.nimbusds.jwt.PlainJWT#parse(",
            "com.nimbusds.jwt.SignedJWT#parse(",
            "io.jsonwebtoken.JwtParser#parseClaimsJwt(",
            "io.jsonwebtoken.JwtParser#parseUnsecuredClaims(");

    /// Calls that check the signature, or have it checked.
    private static final Pattern CHECKS =
            Pattern.compile("(?i).*(?:verif|validat|process|parseClaimsJws|parseSignedClaims|authenticate).*");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnverifiedTokenRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            method.code().stream()
                    .filter(i -> i.isCall()
                            && READS.stream().anyMatch(i.symbol()::startsWith)
                            && i.args().stream()
                                    .anyMatch(a -> check.flow.taint().holds(method, a)))
                    .findFirst()
                    .filter(i -> !check.isChecked(method))
                    .ifPresent(i -> findings.add(check.finding(method, i)));
        }
        return findings;
    }

    /// Whether the method, one that it runs, or one that leads to it has the signature checked.
    private boolean isChecked(Method method) {
        var near = new ArrayList<Method>(List.of(method));
        method.code().forEach(i -> near.addAll(flow.functions().startedBy(method, i)));
        var callers = List.of(method);
        for (var depth = 0; depth < 2; depth++) {
            callers = callers.stream()
                    .flatMap(m -> flow.program().callers(m).stream())
                    .map(c -> c.method())
                    .distinct()
                    .toList();
            near.addAll(callers);
        }
        return near.stream()
                .anyMatch(m -> CHECKS.matcher(m.name()).matches()
                        || m.code().stream()
                                .anyMatch(i ->
                                        i.isCall() && CHECKS.matcher(i.name()).matches()));
    }

    private Finding.Item finding(Method method, Instruction call) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("nothing checks the signature of this token, so anyone can write one")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        flow.callName(call) + " only reads the content",
                        "neither `" + flow.nameOf(method)
                                + "` nor what calls it verifies the token, which comes from the request"))
                .fix("verify the token with the key of the issuer before you read it")
                .legitIf(
                        "a gateway in front of this server has checked it — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
