package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Resources.Leak;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/// Reports files, connections and thread pools that nothing in the program closes.
@UtilityClass
public final class UnclosedResourceRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            if (method.isStatic() && method.name().equals("main")) {
                // The end of the program closes everything.
                continue;
            }
            var occurrences = new OccurrenceCounter();
            for (var leak : flow.resources().leaks(method)) {
                if (isPool(leak) && runsOnce(flow, method)) {
                    continue;
                }
                findings.add(finding(flow, rule, method, leak, occurrences));
            }
        }
        return findings;
    }

    private static boolean isPool(Leak leak) {
        return leak.type().contains("Executor") || leak.type().endsWith("Pool");
    }

    /// Whether the framework calls the method at the start, so that its threads live as long as the program.
    private static boolean runsOnce(CodeFlow flow, Method method) {
        var declaration = flow.components().declaration(method.key());
        return declaration != null
                && declaration.annotations().stream()
                        .anyMatch(a -> a.simpleName().equals("PostConstruct")
                                || a.simpleName().equals("Bean"));
    }

    private static boolean isInVariable(Method method, Leak leak) {
        return method.code().stream()
                .anyMatch(i -> i.op() == Op.MOVE
                        && i.arg(0) == leak.opened().to()
                        && method.locals().stream().anyMatch(l -> l.register() == i.to()));
    }

    private static Finding.Item finding(
            CodeFlow flow, Rules.Rule rule, Method method, Leak leak, OccurrenceCounter occurrences) {
        var type = Program.simpleName(leak.type());
        var isPool = isPool(leak);
        var evidence = new ArrayList<String>();
        for (var opener : leak.through()) {
            evidence.add("`" + flow.nameOf(opener) + "` opens it and returns it" + flow.at(opener));
        }
        var failure = leak.failure();
        if (failure != null) {
            evidence.add("if " + flow.callName(failure) + " throws" + flow.at(method, failure)
                    + ", the `close()` after it does not run");
        }
        evidence.add(
                isPool
                        ? "its threads keep running, and each call starts new ones"
                        : "it stays open until the garbage collector happens to find it");
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + leak.type()))
                .message(
                        failure == null
                                ? "nothing " + (isPool ? "shuts down" : "closes") + " this `" + type + "`"
                                : "this `" + type + "` stays open when something fails")
                .pos(flow.posOf(method, leak.opened()))
                .evidence(evidence)
                .fix(
                        isPool
                                ? "keep one pool in a field and shut it down with the application, or close this one after use"
                                : "open it in a `try (...)` statement")
                .autofix(
                        !isPool && isInVariable(method, leak)
                                ? new Finding.WrapInTry(flow.posOf(method, leak.opened()))
                                : null)
                .legitIf("it has to stay open as long as the program runs — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
