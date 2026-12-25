package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports requests to other servers and pauses under a lock that all requests need.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class CallUnderLockRule {
    private static final int MAX_CALLS = 4;

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new CallUnderLockRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().runsPerRequest(method)) {
                check.check(method, findings);
            }
        }
        return findings;
    }

    private void check(Method method, List<Finding.Item> findings) {
        var reported = new TreeSet<String>();
        for (var i : method.code()) {
            var way = waits(method, i);
            if (way.isEmpty() || way.size() > MAX_CALLS) {
                continue;
            }
            flow.locks().heldAt(method, i).stream()
                    .filter(lock -> flow.locks().takes(method, lock)
                            && isShared(method, lock)
                            && isNeeded(method, lock)
                            && reported.add(lock))
                    .findFirst()
                    .ifPresent(lock -> findings.add(finding(method, lock, way)));
        }
    }

    /// The way to a request or a pause that the instruction leads to, or an empty list.
    private List<Caller> waits(Method method, Instruction i) {
        return i.symbol().startsWith("java.lang.Thread#sleep(")
                ? List.of(new Caller(method, i))
                : flow.remote().way(method, Kind.SERVER, i);
    }

    /// Whether two requests meet at the lock.
    private boolean isShared(Method method, String lock) {
        return lock.equals("this")
                ? flow.components().isSingleton(method.owner())
                : flow.components().isShared(lock) || flow.program().type(lock) != null;
    }

    /// Whether somebody waits for more than the end of the same work: another method takes the lock, or this one
    /// returns
    /// something.
    private boolean isNeeded(Method method, String lock) {
        return !method.returnType().equals("void")
                || flow.program().methods().stream()
                        .anyMatch(m -> !m.key().equals(method.key())
                                && (!lock.equals("this") || m.owner().equals(method.owner()))
                                && flow.locks().takes(m, lock));
    }

    private Finding.Item finding(Method method, String lock, List<Caller> way) {
        var last = way.get(way.size() - 1).call();
        var isPause = last.symbol().startsWith("java.lang.Thread#sleep(");
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add(
                lock.equals("this")
                        ? "there is one `" + Program.simpleName(method.owner()) + "`, so all requests share this lock"
                        : "all requests share this lock");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + lock)
                .message("`" + flow.nameOf(method) + "` holds a lock while it "
                        + (isPause ? "sleeps" : "waits for another server")
                        + ", and the other requests that need it wait as well")
                .pos(flow.posOf(method, way.get(0).call()))
                .evidence(evidence)
                .fix(
                        isPause
                                ? "sleep outside of the lock"
                                : "make the request before taking the lock, and only hold it while you store the result")
                .legitIf("only one request at a time may do this — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
