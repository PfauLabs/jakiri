package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Method.Local;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports checks of one parameter whose message speaks of another one that nothing checks.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class WrongArgumentCheckedRule {
    /// What methods that check an argument are called, such as `requireNonNull` and `notBlank`.
    private static final Pattern CHECK = Pattern.compile("^(require|check|assert|ensure|verify|validate|not|has|is)");

    private static final Pattern FIRST_WORD = Pattern.compile("^\\W*(\\w+)");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;
    private final List<Local> parameters;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            var parameters = method.locals().stream()
                    .filter(l -> method.parameters().contains(l.register()))
                    .toList();
            if (parameters.size() > 1) {
                new WrongArgumentCheckedRule(flow, rule, method, parameters).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var occurrences = new OccurrenceCounter();
        for (var call : method.code()) {
            if (call.op() != Op.CALL_STATIC || call.args().size() != 2 || !isCheck(call)) {
                continue;
            }
            var checked = parameter(call.arg(0));
            var named = named(call.arg(1));
            if (checked != null && named != null && !named.equals(checked) && !isChecked(call, named)) {
                findings.add(finding(call, checked, named, occurrences));
            }
        }
    }

    private static boolean isCheck(Instruction call) {
        return CHECK.matcher(call.name()).find();
    }

    private @Nullable Local parameter(int register) {
        return parameters.stream()
                .filter(p -> p.register() == register)
                .findFirst()
                .orElse(null);
    }

    /// The parameter that a message starts with.
    private @Nullable Local named(int register) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null || origin.op() != Op.CONSTANT || !origin.type().equals("java.lang.String")) {
            return null;
        }
        var word = FIRST_WORD.matcher(origin.symbol());
        return word.find()
                ? parameters.stream()
                        .filter(p -> p.name().equals(word.group(1)))
                        .findFirst()
                        .orElse(null)
                : null;
    }

    private boolean isChecked(Instruction call, Local parameter) {
        return method.code().stream()
                .anyMatch(i ->
                        i.symbol().equals(call.symbol()) && !i.args().isEmpty() && i.arg(0) == parameter.register());
    }

    private Finding.Item finding(Instruction call, Local checked, Local named, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + named.name()))
                .message("this checks `" + checked.name() + "`, but its message is about `" + named.name() + "`")
                .pos(flow.posOf(method, call))
                .evidence(List.of("no " + flow.callName(call) + " of this method gets `" + named.name() + "`"))
                .fix("pass `" + named.name() + "`")
                .autofix(Finding.Rewrite.of(
                        flow.posOf(method, call), "(\\(\\s*)" + checked.name() + "(?=\\s*[,)])", "$1" + named.name()))
                .legitIf("the message is right as it is — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
