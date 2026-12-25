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
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports a property that gets the value of another one, although the source has one of its own name.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class CrossedMappingRule {
    private static final int MIN_STRAIGHT = 2;

    /// A property of the target that is set from one of the source.
    private record Copy(Instruction set, Instruction read, String to, String from) {
        boolean isStraight() {
            return to.equals(from);
        }
    }

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new CrossedMappingRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            check.check(method, findings);
        }
        return findings;
    }

    private void check(Method method, List<Finding.Item> findings) {
        // The source is the object that is read, so that two objects of one class stay apart.
        Map<String, List<Copy>> bySource = new TreeMap<>();
        for (var set : method.code()) {
            if (set.op() != Op.CALL || set.args().size() != 2) {
                continue;
            }
            var read = flow.onlyOrigin(method, set.arg(1));
            if (read != null && read.op() == Op.CALL && read.args().size() == 1) {
                bySource.computeIfAbsent(Keys.owner(set.symbol()) + " " + read.arg(0), k -> new ArrayList<>())
                        .add(new Copy(set, read, CodeFlow.memberName(set.name()), CodeFlow.memberName(read.name())));
            }
        }
        for (var copies : bySource.values()) {
            if (copies.stream().filter(Copy::isStraight).count() < MIN_STRAIGHT) {
                continue;
            }
            for (var copy : copies) {
                var isTwice =
                        copies.stream().anyMatch(o -> o.isStraight() && o.from().equals(copy.from()));
                if (!copy.isStraight() && isTwice && isMissed(method, copy)) {
                    findings.add(finding(method, copy));
                }
            }
        }
    }

    /// Whether the source has the property that the target asks for, and the method never reads it.
    private boolean isMissed(Method method, Copy copy) {
        var getter = getter(copy);
        return !getter.isEmpty()
                && method.code().stream().noneMatch(i -> i.symbol().equals(keyOf(copy, getter)));
    }

    /// The method of the source that returns the property with the name of the target's, or an empty string.
    private String getter(Copy copy) {
        var capital = Character.toUpperCase(copy.to().charAt(0)) + copy.to().substring(1);
        return Stream.of("get" + capital, "is" + capital, copy.to())
                .filter(name -> {
                    var getter = flow.program().method(keyOf(copy, name));
                    return getter != null
                            && getter.returnType().equals(copy.read().type());
                })
                .findFirst()
                .orElse("");
    }

    private static String keyOf(Copy copy, String getter) {
        return Keys.owner(copy.read().symbol()) + "#" + getter + "()";
    }

    private Finding.Item finding(Method method, Copy copy) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + copy.to())
                .message("`" + copy.to() + "` gets the value of `" + copy.from() + "`, and nothing reads the `"
                        + copy.to() + "` of the source")
                .pos(flow.posOf(method, copy.set()))
                .evidence(List.of(
                        "`" + copy.from() + "` is copied to its own place as well",
                        "`" + Program.simpleName(Keys.owner(copy.read().symbol())) + "` has a `" + copy.to()
                                + "` of the same type"))
                .fix("copy `" + copy.to() + "`")
                .autofix(Finding.Rewrite.of(
                        flow.posOf(method, copy.read()), "\\b" + copy.read().name() + "(?=\\s*\\()", getter(copy)))
                .legitIf("both are meant to be the same — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
