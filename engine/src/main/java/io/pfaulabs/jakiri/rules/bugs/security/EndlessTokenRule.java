package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.experimental.UtilityClass;

/// Reports signed tokens that nothing ever makes invalid.
@UtilityClass
public final class EndlessTokenRule {
    /// The call that makes a builder, and the one that signs the token.
    private static final Map<String, String> LIBRARIES = Map.of(
            "io.jsonwebtoken.Jwts#builder(", "compact",
            "com.auth0.jwt.JWT#create(", "sign");
    /// Calls that put a whole map into the token, where the end may be, or which makes it no login at all.
    private static final Pattern TAKES_MAP = Pattern.compile("(?i)(?:set|add)?claims|withPayload");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            for (var library : LIBRARIES.entrySet()) {
                var made = method.code().stream()
                        .filter(i -> i.op() == Op.CALL_STATIC && i.symbol().startsWith(library.getKey()))
                        .findFirst();
                var signed = method.code().stream()
                        .filter(i -> i.op() == Op.CALL && i.name().equals(library.getValue()))
                        .filter(i -> i.symbol().contains("jwt") || i.symbol().contains("jsonwebtoken"))
                        .findFirst();
                if (made.isPresent()
                        && signed.isPresent()
                        && !mayExpire(
                                flow,
                                method,
                                Loop.dependents(
                                        method,
                                        made.get().to(),
                                        0,
                                        method.code().size()))) {
                    findings.add(Finding.Item.builder()
                            .rule(rule)
                            .key(method.key())
                            .message("this token never expires, so whoever gets hold of one is logged in forever")
                            .pos(flow.posOf(method, signed.get()))
                            .evidence(List.of(
                                    "`" + flow.nameOf(method) + "` signs it without a time at which it ends",
                                    "nothing in `" + Program.simpleName(method.owner())
                                            + "` lets tokens expire in another way"))
                            .fix("set the end with `"
                                    + (library.getValue().equals("sign") ? "withExpiresAt" : "expiration")
                                    + "`, and give out a new token from time to time")
                            .legitIf(
                                    "tokens can be revoked somewhere else — suppress with `" + rule.suppression() + "`")
                            .build());
                }
            }
        }
        return findings;
    }

    /// Whether the method, its helpers or anything in its class sets a time or keeps the tokens in a store that does.
    private static boolean mayExpire(CodeFlow flow, Method method, Set<Integer> token) {
        return method.code().stream()
                        .anyMatch(i -> i.isCall() && TAKES_MAP.matcher(i.name()).matches())
                || Stream.concat(
                                flow.program().methods().stream()
                                        .filter(m -> m.owner().equals(method.owner())),
                                method.code().stream()
                                        .filter(i ->
                                                i.isCall() && i.args().stream().anyMatch(token::contains))
                                        .flatMap(i -> flow.program().allTargets(i).stream()))
                        .flatMap(m -> m.code().stream())
                        .anyMatch(i -> (i.isCall()
                                        && i.name().toLowerCase(Locale.ROOT).contains("expir"))
                                || (i.op() == Op.CONSTANT
                                        && i.symbol().toLowerCase(Locale.ROOT).equals("exp")));
    }
}
