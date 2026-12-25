package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.bugs.data.Transactions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports fields of a shared object that carry the data of one request from one of its methods to the next.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SharedRequestStateRule {
    private static final int MAX_CALLS = 4;

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Set<String> reported = new TreeSet<>();

    /// An instruction, and the method that it is in.
    private record Place(Method method, Instruction at) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new SharedRequestStateRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().runsPerRequest(method)
                    && check.flow.components().isSingleton(method.owner())
                    && method.lock().isEmpty()) {
                check.checkMethod(method, findings);
            }
        }
        return findings;
    }

    private void checkMethod(Method method, List<Finding.Item> findings) {
        for (var at = 0; at < method.code().size(); at++) {
            var write = method.code().get(at);
            if (write.op() != Op.SET_FIELD
                    || write.args().size() != 2
                    || !Keys.owner(write.symbol()).equals(method.owner())
                    || !comesFromCaller(method, write.arg(1), 0)
                    || !flow.locks().heldAt(method, write).isEmpty()) {
                continue;
            }
            var read = readAfter(method, at, write.symbol());
            if (read != null && !isSetting(write.symbol()) && reported.add(write.symbol())) {
                findings.add(finding(new Place(method, write), read));
            }
        }
    }

    /// Whether some request reads the field and does not write it, so that it is meant to be shared.
    private boolean isSetting(String field) {
        return flow.program().methods().stream()
                .filter(m -> Transactions.isHandler(flow, m) || Transactions.isBackground(flow, m))
                .anyMatch(handler -> {
                    var used = usedBy(handler, field);
                    return used.contains(Op.GET_FIELD) && !used.contains(Op.SET_FIELD);
                });
    }

    /// Whether a request reads the field, writes it, or both.
    private Set<Op> usedBy(Method handler, String field) {
        var used = EnumSet.noneOf(Op.class);
        var seen = new TreeSet<>(Set.of(handler.key()));
        var pending = new ArrayDeque<>(List.of(handler));
        while (!pending.isEmpty()) {
            var method = pending.remove();
            for (var i : method.code()) {
                if (i.symbol().equals(field)) {
                    used.add(i.op());
                }
                flow.functions().startedBy(method, i).stream()
                        .filter(m -> seen.add(m.key()))
                        .forEach(pending::add);
            }
        }
        return used;
    }

    /// Whether the value is a parameter, or something that was looked up or made with one.
    private boolean comesFromCaller(Method method, int register, int depth) {
        if (method.parameters().stream().skip(method.hasReceiver() ? 1 : 0).anyMatch(p -> p == register)) {
            return true;
        }
        if (depth > 2) {
            return false;
        }
        var origins = flow.functions().origins(method, register);
        return origins.isEmpty()
                ? isCopyOfParameter(method, register)
                : origins.stream()
                        .anyMatch(o -> (o.isCall() || o.op() == Op.NEW || o.op() == Op.GET_FIELD)
                                && o.args().stream()
                                        .anyMatch(a -> a != method.self() && comesFromCaller(method, a, depth + 1)));
    }

    private static boolean isCopyOfParameter(Method method, int register) {
        return method.code().stream()
                .anyMatch(i -> i.to() == register
                        && (i.op() == Op.MOVE || i.op() == Op.CAST)
                        && method.parameters().contains(i.arg(0))
                        && i.arg(0) != method.self());
    }

    /// A place that the same request gets to after the write, and that takes the value out of the field again.
    private @Nullable Place readAfter(Method method, int write, String field) {
        for (var i : method.code().subList(write + 1, method.code().size())) {
            var read = readBy(method, i, field, new TreeSet<>(), 0);
            if (read != null) {
                return read;
            }
        }
        return null;
    }

    private @Nullable Place readBy(Method method, Instruction i, String field, Set<String> seen, int depth) {
        if (i.op() == Op.GET_FIELD && i.symbol().equals(field)) {
            return new Place(method, i);
        }
        if (depth < MAX_CALLS) {
            for (var target : flow.functions().startedBy(method, i)) {
                if (target.owner().equals(method.owner()) && seen.add(target.key())) {
                    for (var inner : target.code()) {
                        if (inner.op() == Op.SET_FIELD && inner.symbol().equals(field)) {
                            break;
                        }
                        var read = readBy(target, inner, field, seen, depth + 1);
                        if (read != null) {
                            return read;
                        }
                    }
                }
            }
        }
        return null;
    }

    private Finding.Item finding(Place write, Place read) {
        var field = write.at().symbol();
        var name = "`" + Keys.member(field) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(field)
                .message("all requests share " + name + ", so one of them can get the data of another")
                .pos(flow.posOf(write.method(), write.at()))
                .evidence(List.of(
                        "`" + flow.nameOf(write.method()) + "` runs for each request and keeps its own data here",
                        "`" + flow.nameOf(read.method()) + "` reads it afterwards" + flow.at(read.method(), read.at())
                                + ", and another request may have changed it in between",
                        "there is only one `" + Program.simpleName(Keys.owner(field)) + "` for all requests"))
                .fix("pass the value as a parameter and remove the field")
                .legitIf("requests never come at the same time — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
