package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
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

/// Reports values that are read from a thread-safe map or variable, changed, and written back in a separate step.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LostUpdateRule {
    private static final Set<String> READS = Set.of("get", "getOrDefault", "getPlain", "getAcquire");
    private static final Set<String> WRITES = Set.of("put", "replace", "set", "lazySet", "getAndSet");
    private static final int MAX_STEPS = 6;

    /// What a variable is changed with when several threads write it.
    private static final Set<String> ATOMIC_UPDATES = Set.of(
            "accumulateAndGet",
            "addAndGet",
            "compareAndSet",
            "decrementAndGet",
            "getAndAdd",
            "getAndDecrement",
            "getAndIncrement",
            "getAndUpdate",
            "incrementAndGet",
            "updateAndGet");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Set<String> manyWriters;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var manyWriters = new TreeSet<String>();
        for (var method : flow.program().methods()) {
            for (var call : method.code()) {
                if (call.op() == Op.CALL && ATOMIC_UPDATES.contains(call.name())) {
                    flow.functions().origins(method, call.arg(0)).stream()
                            .filter(i -> i.op() == Op.GET_FIELD)
                            .forEach(i -> manyWriters.add(i.symbol()));
                }
            }
        }
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            if (!method.isConstructor() && !method.name().startsWith("<")) {
                new LostUpdateRule(flow, rule, manyWriters, method).check(findings);
            }
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        var occurrences = new OccurrenceCounter();
        for (var write : method.code()) {
            if (write.op() != Op.CALL || !isWrite(write)) {
                continue;
            }
            var field = sharedField(write.arg(0));
            if (field == null || (!CodeFlow.isMap(write.symbol()) && !manyWriters.contains(field))) {
                continue;
            }
            var read = readBehind(write.arg(write.args().size() - 1), field);
            var isGuarded = flow.locks().accesses().getOrDefault(field, List.of()).stream()
                    .anyMatch(a -> a.method().equals(method) && !a.held().isEmpty());
            if (read != null && isSameKey(read, write) && !isGuarded) {
                findings.add(finding(read, write, field, occurrences));
            }
        }
    }

    /// Two arguments are a comparison with the old value, except in a map.
    private static boolean isWrite(Instruction call) {
        var isMap = CodeFlow.isMap(call.symbol());
        return WRITES.contains(call.name()) && call.args().size() == (isMap ? 3 : 2);
    }

    private @Nullable String sharedField(int register) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null || origin.op() != Op.GET_FIELD) {
            return null;
        }
        var type = origin.type();
        var isShared = (type.startsWith("java.util.concurrent.Concurrent") && type.contains("Map"))
                || (type.startsWith("java.util.concurrent.atomic.Atomic") && !type.endsWith("Array"));
        return isShared ? origin.symbol() : null;
    }

    /// The read of the same field that the written value is computed from, or null if it is a new value or the old
    /// one.
    private @Nullable Instruction readBehind(int value, String field) {
        var pending = new TreeSet<Integer>(Set.of(value));
        for (var step = 0; step < MAX_STEPS && !pending.isEmpty(); step++) {
            var next = new TreeSet<Integer>();
            for (var register : pending) {
                for (var origin : flow.functions().origins(method, register)) {
                    if (step > 0 && isRead(origin) && field.equals(sharedField(origin.arg(0)))) {
                        return origin;
                    }
                    if (origin.op() == Op.BINARY || origin.op() == Op.UNARY || origin.op() == Op.NEW) {
                        next.addAll(origin.args());
                    } else if (origin.isCall() && !isRead(origin)) {
                        next.addAll(origin.args());
                    }
                }
            }
            pending = next;
        }
        return null;
    }

    private static boolean isRead(Instruction i) {
        return i.op() == Op.CALL
                && READS.contains(i.name())
                && (i.symbol().startsWith("java.util.concurrent.") || i.symbol().startsWith("java.util.Map#"));
    }

    private boolean isSameKey(Instruction read, Instruction write) {
        if (read.args().size() < 2) {
            return true;
        }
        var a = read.arg(1);
        var b = write.arg(1);
        var origins = flow.functions().origins(method, a);
        return a == b || (!origins.isEmpty() && origins.equals(flow.functions().origins(method, b)));
    }

    private Finding.Item finding(Instruction read, Instruction write, String field, OccurrenceCounter occurrences) {
        var name = "`" + Keys.member(field) + "`";
        var isMap = read.args().size() > 1;
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + field))
                .message("this overwrites what another thread has put into " + name + " since the value was read")
                .pos(flow.posOf(method, write))
                .evidence(List.of(
                        "the new value comes from the one read before" + flow.at(method, read),
                        name + " is thread-safe, but only within one call"))
                .fix(isMap ? "use `compute` or `merge`" : "use `updateAndGet`, `incrementAndGet` or `compareAndSet`")
                .autofix(
                        isMap
                                ? Finding.Rewrite.of(
                                        flow.posOf(method, write),
                                        "\\A(\\w+)\\.put\\((\\w+), \\1\\.getOrDefault\\(\\2, 0\\) \\+ (\\w+)\\)\\z",
                                        "$1.merge($2, $3, Integer::sum)")
                                : Finding.Rewrite.of(
                                        flow.posOf(method, write),
                                        "\\A(\\w+)\\.set\\(\\1\\.get\\(\\) \\+ ([\\w.]+)\\)\\z",
                                        "$1.addAndGet($2)"))
                .legitIf("only one thread writes — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
