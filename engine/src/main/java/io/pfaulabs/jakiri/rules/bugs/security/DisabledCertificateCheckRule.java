package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports code that accepts any TLS certificate, or a certificate for another host.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class DisabledCertificateCheckRule {
    private static final List<String> TRUSTING = List.of(
            "io.netty.handler.ssl.util.InsecureTrustManagerFactory#INSTANCE",
            "org.apache.http.conn.ssl.NoopHostnameVerifier#",
            "org.apache.http.conn.ssl.SSLConnectionSocketFactory#ALLOW_ALL_HOSTNAME_VERIFIER",
            "org.apache.http.conn.ssl.TrustAllStrategy#",
            "org.apache.http.ssl.TrustAllStrategy#",
            "org.apache.hc.client5.http.ssl.NoopHostnameVerifier#",
            "org.apache.hc.client5.http.ssl.TrustAllStrategy#");

    private static final String CERTIFICATE = "#checkServerTrusted(";
    private static final String HOST = "javax.net.ssl.HostnameVerifier";

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new DisabledCertificateCheckRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            if (method.overrides().stream().anyMatch(o -> o.contains(CERTIFICATE)) && isEmpty(method)) {
                findings.add(check.finding(
                        method,
                        check.flow.posOf(method, method.start(), method.end()),
                        "this accepts the certificate of any server",
                        "`checkServerTrusted` does nothing, and only an exception refuses a certificate",
                        occurrences));
            }
            for (var i : method.code()) {
                if (i.op() != Op.CONSTANT && TRUSTING.stream().anyMatch(i.symbol()::startsWith)) {
                    findings.add(check.finding(
                            method,
                            check.flow.posOf(method, i),
                            "this turns off a check of the server's certificate",
                            "`" + CodeFlow.shortName(i.symbol()) + "` accepts everything",
                            occurrences));
                } else if (check.isLambdaForHosts(i)) {
                    findings.add(check.finding(
                            method,
                            check.flow.posOf(method, i),
                            "this accepts a certificate that was made for another server",
                            "the `HostnameVerifier` returns `true` for every host",
                            occurrences));
                }
            }
            if (method.overrides().stream().anyMatch(o -> o.startsWith(HOST + "#verify("))
                    && check.returnsTrue(method)) {
                findings.add(check.finding(
                        method,
                        check.flow.posOf(method, method.start(), method.end()),
                        "this accepts a certificate that was made for another server",
                        "`verify` returns `true` for every host",
                        occurrences));
            }
        }
        return findings;
    }

    private boolean isLambdaForHosts(Instruction i) {
        var function =
                i.op() == Op.LAMBDA && i.type().equals(HOST) ? flow.program().method(i.symbol()) : null;
        return function != null && returnsTrue(function);
    }

    /// Whether the method does nothing at all, apart from writing to a log.
    private static boolean isEmpty(Method method) {
        return method.code().stream()
                .noneMatch(i -> i.op() == Op.THROW || (i.isCall() && !i.symbol().contains("Logger#")));
    }

    private boolean returnsTrue(Method method) {
        var returned = method.code().stream()
                .filter(i -> i.op() == Op.RETURN && !i.args().isEmpty())
                .toList();
        return !returned.isEmpty()
                && returned.stream().allMatch(i -> {
                    var origin = flow.onlyOrigin(method, i.arg(0));
                    return origin != null
                            && origin.op() == Op.CONSTANT
                            && origin.symbol().equals("true");
                });
    }

    private Finding.Item finding(Method method, Pos pos, String message, String reason, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key()))
                .message(message)
                .pos(pos)
                .evidence(List.of(reason, "anyone between the two can then read and change what is sent"))
                .fix("put the certificate of the server into a trust store and leave the checks on")
                .legitIf("the connection never leaves this machine — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
