package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Locks.Access;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports loops of a thread that wait for a plain field to change, which the thread may never see.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class StaleFlagRule {
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            if (method.isFunction() || method.overrides().contains("java.lang.Runnable#run()")) {
                new StaleFlagRule(flow, rule, method).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var code = method.code();
        var occurrences = new OccurrenceCounter();
        var seen = new TreeSet<String>();
        for (var end = 0; end < code.size(); end++) {
            var start = code.get(end).target();
            if (start == Instruction.NONE || start > end) {
                continue;
            }
            var loop = code.subList(start, end + 1);
            for (var jump : loop) {
                var isExit = jump.op() == Op.JUMP_IF;
                for (var read : isExit ? flow.functions().origins(method, jump.arg(0)) : List.<Instruction>of()) {
                    if (read.op() == Op.GET_FIELD && loop.contains(read) && !changes(loop, read.symbol())) {
                        var writer = writerElsewhere(read);
                        if (writer != null && seen.add(read.symbol())) {
                            findings.add(finding(read, writer, occurrences));
                        }
                    }
                }
            }
        }
    }

    /// Whether the loop itself changes the field or takes a lock, after which it sees the changes of others.
    private boolean changes(List<Instruction> loop, String field) {
        return loop.stream()
                .anyMatch(i -> i.op() == Op.LOCK
                        || (i.op() == Op.SET_FIELD && i.symbol().equals(field))
                        || (i.isCall()
                                && flow.program().targets(i).stream()
                                        .anyMatch(t -> !t.lock().isEmpty() || writes(t, field, new TreeSet<>()))));
    }

    private boolean writes(Method target, String field, Set<String> seen) {
        return seen.add(target.key())
                && target.code().stream()
                        .anyMatch(i -> (i.op() == Op.SET_FIELD && i.symbol().equals(field))
                                || (i.isCall()
                                        && flow.program().targets(i).stream().anyMatch(t -> writes(t, field, seen))));
    }

    /// A write of the field in a method that no thread starts with, without a lock that both would have to hold.
    private @Nullable Access writerElsewhere(Instruction read) {
        var field = flow.program().field(read.symbol());
        if (field == null || field.isVolatile() || field.isFinal()) {
            return null;
        }
        var accesses = flow.locks().accesses().getOrDefault(read.symbol(), List.of());
        var isGuarded = accesses.stream()
                .anyMatch(a -> a.instruction().equals(read)
                        && a.method().equals(method)
                        && !a.held().isEmpty());
        return isGuarded
                ? null
                : accesses.stream()
                        .filter(a -> a.isWrite()
                                && !a.method().equals(method)
                                && !a.method().isConstructor()
                                && !a.method().name().startsWith("<"))
                        .findFirst()
                        .orElse(null);
    }

    private Finding.Item finding(Instruction read, Access writer, OccurrenceCounter occurrences) {
        var name = "`" + Keys.member(read.symbol()) + "`";
        var declaration = flow.components().declaration(read.symbol());
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + read.symbol()))
                .message("this loop may never see that " + name + " has changed")
                .pos(flow.posOf(method, read))
                .evidence(List.of(
                        "`" + flow.nameOf(writer.method()) + "` changes it in another thread"
                                + flow.at(writer.method(), writer.instruction()),
                        name + " is not `volatile`, so the compiled loop may read it only once"))
                .fix("make " + name + " `volatile`")
                .autofix(
                        declaration == null
                                ? null
                                : Finding.Rewrite.of(
                                        declaration.declPos(),
                                        "\\A((?:@\\w+\\s+|(?:public|protected|private|static|transient)\\s+)*)",
                                        "$1volatile "))
                .legitIf("the loop and the change run in the same thread — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
