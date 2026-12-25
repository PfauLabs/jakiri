package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports secrets that `equals` compares with what a request brings.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class EarlyExitComparisonRule {
    private static final int MAX_CALLS = 3;
    private static final Set<String> COMPARES = Set.of(
            "java.lang.String#equals(java.lang.Object)",
            "java.lang.String#equalsIgnoreCase(java.lang.String)",
            "java.util.Objects#equals(java.lang.Object,java.lang.Object)",
            "java.util.Arrays#equals(byte[],byte[])");
    private static final Pattern SECRET =
            Pattern.compile("(?i).*(?:api_?key|secret|(?:access|admin|auth|shared)_?token)");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new EarlyExitComparisonRule(program.flow(), rule);
        Map<String, Finding.Item> findings = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            if (!check.flow.components().runsPerRequest(method)) {
                continue;
            }
            for (var i : method.code()) {
                if (i.isCall() && COMPARES.contains(i.symbol())) {
                    var secret = check.secret(method, i.arg(0));
                    var other = i.arg(1);
                    if (secret.isEmpty()) {
                        secret = check.secret(method, i.arg(1));
                        other = i.arg(0);
                    }
                    if (!secret.isEmpty() && check.isFromOutside(method, other)) {
                        findings.putIfAbsent(method.key(), check.finding(method, i, secret));
                    }
                }
            }
        }
        return List.copyOf(findings.values());
    }

    /// What makes the value a secret, or an empty text.
    private String secret(Method method, int register) {
        for (var origin : flow.functions().origins(method, register)) {
            if (origin.op() == Op.GET_FIELD
                    && SECRET.matcher(origin.symbol()).matches()
                    && flow.strings(method, register) == null) {
                return "`" + origin.symbol().replaceFirst(".*#", "") + "` is a secret of the program";
            }
            if (origin.isCall() && signs(origin, 0)) {
                return flow.callName(origin) + " makes the right signature";
            }
        }
        return "";
    }

    /// Whether the call leads to a signature with a secret key.
    private boolean signs(Instruction call, int depth) {
        if (call.symbol().startsWith("javax.crypto.Mac#doFinal(")) {
            return true;
        }
        return depth < MAX_CALLS
                && call.isCall()
                && flow.program().allTargets(call).stream()
                        .filter(t -> !t.returnType().equals("boolean"))
                        .anyMatch(t -> returnsSignature(t, depth));
    }

    private boolean returnsSignature(Method method, int depth) {
        for (var at = 0; at < method.code().size(); at++) {
            var i = method.code().get(at);
            if (i.isCall() && signs(i, depth + 1)) {
                var made = madeOf(method, i.to());
                if (method.code().stream()
                        .anyMatch(r -> r.op() == Op.RETURN && r.args().stream().anyMatch(made::contains))) {
                    return true;
                }
            }
        }
        return false;
    }

    /// The registers with anything that is made of the value, also a letter at a time in a `StringBuilder` or an array.
    private static Set<Integer> madeOf(Method method, int value) {
        var code = method.code();
        var made = new TreeSet<Integer>(Loop.dependents(method, value, 0, code.size()));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var i : code) {
                var isFilled = i.op() == Op.SET_ELEMENT
                        || (i.op() == Op.CALL && i.receiverType().startsWith("java.lang.StringBu"));
                if (isFilled
                        && !made.contains(i.arg(0))
                        && i.args().stream().skip(1).anyMatch(made::contains)) {
                    made.add(i.arg(0));
                    made.addAll(Loop.dependents(method, i.arg(0), 0, code.size()));
                    isChanged = true;
                }
            }
        }
        return made;
    }

    /// Whether the other side is no value of the program itself: no constant, and nothing that was just made here.
    private boolean isFromOutside(Method method, int register) {
        return flow.strings(method, register) == null
                && flow.functions().origins(method, register).stream()
                        .allMatch(o -> o.op() != Op.CONSTANT && o.op() != Op.GET_FIELD && !signs(o, 0));
    }

    private Finding.Item finding(Method method, Instruction compare, String secret) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("the time that this comparison takes tells an attacker how much of a guess is right")
                .pos(flow.posOf(method, compare))
                .evidence(List.of(secret, flow.callName(compare) + " stops at the first character that is different"))
                .fix("compare the bytes with `MessageDigest.isEqual`, which always takes the same time")
                .legitIf("nobody outside can send requests — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
