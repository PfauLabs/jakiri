package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports thread locals that keep the data of one request for the next one on the same thread.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LeftoverThreadLocalRule {
    private static final Set<String> EMPTIES =
            Set.of("clear", "poll", "pollFirst", "pollLast", "pop", "removeFirst", "removeLast");
    private static final Set<String> FILLS = Set.of("add", "addAll", "addFirst", "addLast", "push", "put", "putAll");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LeftoverThreadLocalRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        check.uses().forEach((field, uses) -> {
            var sets = uses.stream()
                    .filter(u -> u.call().name().equals("set"))
                    .filter(u -> check.flow.isReportable(u.method()))
                    .toList();
            if (!sets.isEmpty() && uses.stream().noneMatch(check::clears) && !check.isCache(sets, uses)) {
                findings.add(check.finding(field, sets.get(0)));
            }
        });
        return findings;
    }

    /// The calls on each field with a thread local.
    private Map<String, List<Caller>> uses() {
        var result = new TreeMap<String, List<Caller>>();
        for (var method : flow.program().methods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL && isThreadLocal(Keys.owner(i.symbol()))) {
                    flow.functions().origins(method, i.arg(0)).stream()
                            .filter(o -> o.op() == Op.GET_FIELD)
                            .forEach(o -> result.computeIfAbsent(o.symbol(), k -> new ArrayList<>())
                                    .add(new Caller(method, i)));
                }
            }
        }
        return result;
    }

    private static boolean isThreadLocal(String type) {
        return type.equals("java.lang.ThreadLocal") || type.equals("java.lang.InheritableThreadLocal");
    }

    /// Whether the call takes the value away, or puts back what was there before.
    private boolean clears(Caller use) {
        if (use.call().name().equals("remove")) {
            return true;
        }
        if (use.call().name().equals("get")) {
            return isEmptied(use);
        }
        var origins = use.call().name().equals("set")
                ? flow.functions().origins(use.method(), use.call().arg(1))
                : List.<Instruction>of();
        return !origins.isEmpty()
                && origins.stream()
                        .allMatch(o -> o.op() == Op.CONSTANT
                                || (o.op() == Op.GET_FIELD && o.args().isEmpty())
                                || (o.op() == Op.CALL && isThreadLocal(Keys.owner(o.symbol()))));
    }

    /// Whether the method takes out again what the collection in the thread local has.
    private boolean isEmptied(Caller get) {
        return get.method().code().stream()
                .anyMatch(i -> i.op() == Op.CALL
                        && EMPTIES.contains(i.name())
                        && flow.functions().origins(get.method(), i.arg(0)).contains(get.call()));
    }

    /// Whether each thread keeps an object for itself on purpose: made here, and only if there is none yet.
    private boolean isCache(List<Caller> sets, List<Caller> uses) {
        return sets.stream()
                .allMatch(set -> uses.stream()
                                .anyMatch(u -> u.method().equals(set.method())
                                        && u.call().name().equals("get")
                                        && u.call().start() < set.call().start())
                        && flow.functions().origins(set.method(), set.call().arg(1)).stream()
                                .allMatch(o -> o.op() == Op.NEW || o.isCall())
                        && !isFilled(set));
    }

    /// Whether the method also puts something that it was given into the object, as into a map with the current user.
    private boolean isFilled(Caller set) {
        var method = set.method();
        var object = flow.functions().origins(method, set.call().arg(1));
        return method.code().stream()
                .filter(i -> i.op() == Op.CALL && FILLS.contains(i.name()))
                .filter(i -> flow.functions().origins(method, i.arg(0)).equals(object))
                .flatMap(i -> i.args().stream().skip(1))
                .anyMatch(a -> CodeFlow.parameterIn(method, a) >= 0);
    }

    private Finding.Item finding(String field, Caller set) {
        var name = "`" + Keys.member(field) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(field)
                .message(name + " is never cleared, so the next request on this thread sees the value of this one")
                .pos(flow.posOf(set.method(), set.call()))
                .evidence(List.of(
                        "`" + flow.nameOf(set.method()) + "` sets it, and nothing in the program calls `remove()`",
                        "a server uses its threads again for the requests of other people"))
                .fix("call `" + Keys.member(field) + ".remove()` in a `finally` when the request ends")
                .legitIf("each thread only ever serves one task — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
