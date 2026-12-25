package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Effects;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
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
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports loops over a collection that call a method which changes the same collection.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ModifiedWhileIteratingRule {
    private static final String ITERATOR = "java.lang.Iterable#iterator()";
    private static final String NEXT = "java.util.Iterator#next()";

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            if (method.hasReceiver()) {
                new ModifiedWhileIteratingRule(flow, rule, method).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var code = method.code();
        var occurrences = new OccurrenceCounter();
        for (var start = 0; start < code.size(); start++) {
            var loop = code.get(start);
            if (!loop.symbol().equals(ITERATOR) || !loop.isImplicit()) {
                continue;
            }
            var field = fieldOf(loop.arg(0));
            if (field == null) {
                continue;
            }
            for (var index = start; index < code.size(); index++) {
                var call = code.get(index);
                if (call.isCall()
                        && !call.isImplicit()
                        && call.op() != Op.CALL_STATIC
                        && call.arg(0) == method.parameters().get(0)
                        && flow.program().allTargets(call).stream()
                                .anyMatch(t -> flow.effects().changedFields(t).contains(field))
                        && isFollowedByNext(start, index)) {
                    findings.add(finding(loop, call, field, occurrences));
                }
            }
        }
    }

    /// The key of the field of `this` that a register was read from, or null.
    private @Nullable String fieldOf(int register) {
        for (var origin : flow.functions().origins(method, register)) {
            if (origin.op() == Op.GET_FIELD
                    && origin.args().size() == 1
                    && origin.arg(0) == method.parameters().get(0)
                    && !isConcurrent(origin)) {
                return origin.symbol();
            }
        }
        return null;
    }

    /// Whether the collection allows changes during a loop, by its declared type or by what the field really holds.
    private boolean isConcurrent(Instruction field) {
        return Stream.concat(Stream.of(field), flow.functions().writtenTo(field.symbol()).stream())
                .anyMatch(i -> i.type().startsWith("java.util.concurrent."));
    }

    /// Whether the loop goes on after the call: the iterator is asked for another element.
    private boolean isFollowedByNext(int loop, int from) {
        var code = method.code();
        var seen = new boolean[code.size()];
        var pending = new ArrayDeque<Integer>();
        pending.add(from + 1);
        while (!pending.isEmpty()) {
            int index = pending.remove();
            if (index >= code.size() || seen[index]) {
                continue;
            }
            seen[index] = true;
            var i = code.get(index);
            if (i.symbol().equals(NEXT) && i.isImplicit() && isIteratorOf(i.arg(0), loop)) {
                return true;
            }
            if (index == loop) {
                continue;
            }
            if (i.target() != Instruction.NONE) {
                pending.add(i.target());
            }
            if (i.op() != Op.JUMP && i.op() != Op.RETURN && i.op() != Op.THROW) {
                pending.add(index + 1);
            }
        }
        return false;
    }

    private boolean isIteratorOf(int register, int loop) {
        return flow.functions().origins(method, register).stream()
                .anyMatch(i -> i.start() == method.code().get(loop).start()
                        && i.symbol().equals(ITERATOR));
    }

    private Finding.Item finding(Instruction loop, Instruction call, String field, OccurrenceCounter occurrences) {
        var target = flow.program().allTargets(call).get(0);
        var change = target.code().stream().filter(Effects::isCollectionChange).findFirst();
        var name = Keys.member(field);
        var evidence = new ArrayList<String>();
        evidence.add("the loop goes over `" + name + "`" + flow.at(method, loop));
        change.ifPresent(c -> evidence.add("`" + flow.nameOf(target) + "` changes it" + flow.at(target, c)));
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("this call changes `" + name + "` while the loop goes over it, and the next step throws "
                        + "`ConcurrentModificationException`")
                .pos(flow.posOf(method, call))
                .evidence(evidence)
                .fix("go over a copy, as in `new ArrayList<>(" + name
                        + ")`, or collect the changes and make them after the loop")
                .autofix(new Finding.Rewrite(
                        List.of(new Finding.Change(flow.posOf(method, loop), "\\A.+\\z", "new ArrayList<>($0)")),
                        List.of("java.util.ArrayList")))
                .legitIf("the loop always ends after the change — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
