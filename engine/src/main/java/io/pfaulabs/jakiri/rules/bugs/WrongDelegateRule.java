package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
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

/// Reports a method of a wrapper that calls another method of the wrapped object than its neighbors do.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class WrongDelegateRule {
    private static final int MIN_NEIGHBORS = 3;

    /// A method that does nothing but call a method of a field with its own parameters.
    private record Forward(Method method, String field, Instruction call) {
        String calledName() {
            return call.name();
        }
    }

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new WrongDelegateRule(program.flow(), rule);
        Map<String, List<Forward>> byField = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            var forward = check.forward(method);
            if (forward != null) {
                byField.computeIfAbsent(method.owner() + " " + forward.field(), k -> new ArrayList<>())
                        .add(forward);
            }
        }
        var findings = new ArrayList<Finding.Item>();
        for (var forwards : byField.values()) {
            var neighbors = forwards.stream().filter(check::isRight).count();
            for (var forward : forwards) {
                if (!check.isRight(forward) && neighbors >= MIN_NEIGHBORS && neighbors > forwards.size() * 3L / 4) {
                    var expected = check.expected(forward);
                    if (expected != null && !check.flow.isDeprecated(expected)) {
                        findings.add(check.finding(forward, expected, neighbors));
                    }
                }
            }
        }
        return findings;
    }

    private @Nullable Forward forward(Method method) {
        if (!method.hasReceiver() || method.isConstructor()) {
            return null;
        }
        Instruction only = null;
        for (var i : method.code()) {
            switch (i.op()) {
                case CALL -> {
                    if (only != null) {
                        return null;
                    }
                    only = i;
                }
                case GET_FIELD, RETURN, CAST, MOVE -> {
                    // Part of a plain forward.
                }
                default -> {
                    return null;
                }
            }
        }
        if (only == null) {
            return null;
        }
        var given = only.args().subList(1, only.args().size());
        if (!given.equals(method.parameters().subList(1, method.parameters().size()))) {
            return null;
        }
        var receiver = flow.onlyOrigin(method, only.arg(0));
        return receiver != null && receiver.op() == Op.GET_FIELD ? new Forward(method, receiver.symbol(), only) : null;
    }

    /// The method of the wrapped object with the name and the parameters of the wrapper's, if there is one.
    private @Nullable String expected(Forward forward) {
        var called = forward.call().symbol();
        var owner = Keys.owner(called);
        var parameters = Keys.member(called).substring(Keys.name(called).length());
        for (var type : flow.program()
                .supertypes(
                        forward.call().detail().isEmpty()
                                ? owner
                                : forward.call().detail())) {
            var key = type + "#" + forward.method().name() + parameters;
            if (flow.program().method(key) != null || flow.program().libraryMethod(key) != null) {
                return key;
            }
        }
        return null;
    }

    /// Whether the two names mean the same, also for a getter with and without its prefix or an old name.
    private boolean isRight(Forward forward) {
        return bare(forward.method().name()).equals(bare(forward.calledName()))
                || flow.isDeprecated(forward.method().key())
                || flow.isDeprecated(forward.call().symbol());
    }

    private static String bare(String name) {
        var end = name.startsWith("get") ? 3 : name.startsWith("is") ? 2 : 0;
        return end > 0 && name.length() > end && Character.isUpperCase(name.charAt(end))
                ? Character.toLowerCase(name.charAt(end)) + name.substring(end + 1)
                : name;
    }

    private Finding.Item finding(Forward forward, String expected, long neighbors) {
        var field = Keys.member(forward.field());
        return Finding.Item.builder()
                .rule(rule)
                .key(forward.method().key())
                .message("`" + forward.method().name() + "` calls `" + field + "." + forward.calledName() + "`, but `"
                        + field + "` also has `" + forward.method().name() + "`")
                .pos(flow.posOf(forward.method(), forward.call()))
                .evidence(List.of(
                        neighbors + " other methods of this class call the method of `" + field
                                + "` with their own name",
                        "`" + CodeFlow.shortName(expected) + "` takes the same parameters"))
                .fix("call `" + field + "." + forward.method().name() + "`")
                .autofix(Finding.Rewrite.of(
                        flow.posOf(forward.method(), forward.call()),
                        "\\b" + forward.calledName() + "(?=\\s*\\()",
                        forward.method().name()))
                .legitIf("the other method is meant — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
