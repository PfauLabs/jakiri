package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Effects;
import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports locks that are released while the transaction with the change that they protect is still open.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LockBeforeCommitRule {
    private static final Set<String> TAKES = Set.of("lock", "lockInterruptibly", "tryLock");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    /// A part of a method that holds a lock.
    private record Held(int from, int to, @Nullable Instruction release) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LockBeforeCommitRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var held = check.held(method);
            var write = held == null ? List.<Caller>of() : check.writeIn(method, held);
            var transaction = write.isEmpty() ? null : Transactions.around(check.flow, method);
            if (held != null && transaction != null) {
                findings.add(check.finding(method, held, write, transaction));
            }
        }
        return findings;
    }

    private @Nullable Held held(Method method) {
        if (!method.lock().isEmpty()) {
            return new Held(0, method.code().size(), null);
        }
        for (var from = 0; from < method.code().size(); from++) {
            if (isTaking(method.code().get(from))
                    && !isForReading(method, method.code().get(from))) {
                for (var to = method.code().size() - 1; to > from; to--) {
                    if (isRelease(method.code().get(to))) {
                        return new Held(from, to, method.code().get(to));
                    }
                }
            }
        }
        return null;
    }

    /// Whether the lock lets others read at the same time, so that it does not protect a change.
    private boolean isForReading(Method method, Instruction taking) {
        return !taking.args().isEmpty()
                && (flow.typeOf(method, taking.arg(0)).endsWith("ReadLock")
                        || taking.receiverType().endsWith("ReadLock")
                        || flow.functions().origins(method, taking.arg(0)).stream()
                                .flatMap(o -> o.op() == Op.GET_FIELD
                                        ? flow.functions().writtenTo(o.symbol()).stream()
                                        : Stream.of(o))
                                .anyMatch(o -> o.name().equals("readLock")));
    }

    private static boolean isTaking(Instruction i) {
        return i.op() == Op.LOCK || (i.op() == Op.CALL && isLock(i) && TAKES.contains(i.name()));
    }

    private static boolean isRelease(Instruction i) {
        return i.op() == Op.UNLOCK
                || (i.op() == Op.CALL && isLock(i) && i.name().equals("unlock"));
    }

    private static boolean isLock(Instruction call) {
        return Keys.owner(call.symbol()).endsWith("Lock");
    }

    /// The way to a change of the database that depends on what was read under the lock, and that is not in a
    /// transaction
    /// of its own.
    private List<Caller> writeIn(Method method, Held held) {
        var region = method.code().subList(held.from(), held.to());
        if (region.stream().anyMatch(i -> isInMemory(method, i))) {
            return List.of();
        }
        var hasRead = false;
        for (var i : region) {
            var way = flow.remote().wayToChange(method, i);
            if (hasRead
                    && !way.isEmpty()
                    && way.stream().skip(1).noneMatch(step -> AfterCommitWriteRule.leaves(flow, step.method()))) {
                return way;
            }
            hasRead |= !flow.remote().way(method, Kind.DATABASE, i).isEmpty();
        }
        return List.of();
    }

    /// Whether the lock protects something that the object keeps in memory, such as a cache.
    private boolean isInMemory(Method method, Instruction i) {
        return i.op() == Op.SET_FIELD
                || (Effects.isCollectionChange(i)
                        && flow.functions().origins(method, i.arg(0)).stream().anyMatch(o -> o.op() == Op.GET_FIELD));
    }

    private Finding.Item finding(Method method, Held held, List<Caller> write, Method transaction) {
        var release = held.release();
        var declaration = flow.components().declaration(method.key());
        var evidence = new ArrayList<>(flow.describeCalls(write));
        evidence.add("the transaction of `" + flow.nameOf(transaction) + "`" + flow.at(transaction)
                + " only commits when that method has returned");
        evidence.add("until then the next thread has the lock and still reads the old data");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + flow.nameOf(method) + "` gives the lock back before its change is committed")
                .pos(
                        release == null && declaration != null
                                ? declaration.pos()
                                : flow.posOf(
                                        method, release == null ? write.get(0).call() : release))
                .evidence(evidence)
                .fix("take the lock first and start the transaction inside of it, in a method of another bean")
                .legitIf(
                        "the lock protects something else than these rows — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
