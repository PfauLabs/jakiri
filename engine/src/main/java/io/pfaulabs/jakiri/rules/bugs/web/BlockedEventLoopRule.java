package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports handlers of a reactive server that wait on one of its few threads, be it several methods away.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class BlockedEventLoopRule {
    private static final int MAX_CALLS = 6;
    private static final Pattern REACTIVE =
            Pattern.compile("reactor\\.core\\.publisher\\.(?:Mono|Flux)|io\\.smallrye\\.mutiny\\.(?:Uni|Multi)");
    private static final Pattern OPERATOR = Pattern.compile("(?:" + REACTIVE.pattern()
            + "|io\\.smallrye\\.mutiny\\.groups\\.\\w+)#(?!from|defer|create|using|generate|block).*");
    private static final Pattern WAITS = Pattern.compile("java\\.lang\\.Thread#sleep\\(.*"
            + "|reactor\\.core\\.publisher\\.(?:Mono#block|Flux#(?:block|toIterable|toStream)).*"
            + "|io\\.smallrye\\.mutiny\\.groups\\.UniAwait#.*"
            + "|java\\.util\\.concurrent\\.CompletableFuture#(?:join|get)\\(.*");
    private static final Set<String> SWITCHES =
            Set.of("subscribeOn", "publishOn", "runSubscriptionOn", "emitOn", "executeBlocking");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, Finding.Item> findings = new TreeMap<>();

    /// A method that runs on a thread of the server, and the calls that lead to it.
    private record Visit(Method method, List<Caller> way) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new BlockedEventLoopRule(program.flow(), rule);
        for (var entry : program.prodDecls) {
            var handler = entry.decl();
            var method = check.flow.program().method(handler.key());
            if (method != null
                    && Components.isHandler(handler)
                    && isReactive(handler)
                    && check.flow.isReportable(method)
                    && !hasThreads(handler, check.flow)
                    && entry.unit().classpathJarNames().stream().noneMatch(jar -> jar.startsWith("spring-webmvc"))) {
                check.follow(method);
            }
        }
        return List.copyOf(check.findings.values());
    }

    private static boolean isReactive(DeclFact handler) {
        return handler.returnType() != null
                && REACTIVE.matcher(handler.returnType().fqName()).matches();
    }

    /// Whether the framework runs the handler on a thread that may wait.
    private static boolean hasThreads(DeclFact handler, CodeFlow flow) {
        var names = Set.of("Blocking", "RunOnVirtualThread", "Transactional", "ExecuteOn");
        return flow.components().has(handler.key(), a -> names.contains(a.simpleName()))
                || (handler.ownerKey() != null
                        && flow.components().has(handler.ownerKey(), a -> names.contains(a.simpleName())));
    }

    private void follow(Method start) {
        var seen = new TreeSet<String>();
        var pending = new ArrayDeque<Visit>();
        pending.add(new Visit(start, List.of()));
        while (!pending.isEmpty()) {
            var visit = pending.remove();
            var method = visit.method();
            if (!seen.add(method.key())
                    || visit.way().size() > MAX_CALLS
                    || method.code().stream().anyMatch(i -> SWITCHES.contains(i.name()))) {
                continue;
            }
            for (var i : method.code()) {
                var way = new ArrayList<>(visit.way());
                way.add(new Caller(method, i));
                if (waits(i)) {
                    findings.putIfAbsent(method.key() + "#" + i.symbol(), finding(start, way));
                }
                var next = i.isCall() && OPERATOR.matcher(i.symbol()).matches()
                        ? flow.functions().givenTo(method, i)
                        : flow.functions().startedBy(method, i);
                next.forEach(target -> pending.add(new Visit(target, way)));
            }
        }
    }

    private boolean waits(Instruction i) {
        if (!i.isCall()) {
            return false;
        }
        if (WAITS.matcher(i.symbol()).matches()) {
            return true;
        }
        var kind = flow.remote().kindOf(i);
        return kind != null
                && !REACTIVE.matcher(i.type()).matches()
                && !i.type().endsWith("Publisher")
                && (kind == Kind.SERVER || !isReactiveClient(i));
    }

    private boolean isReactiveClient(Instruction i) {
        var receiver = i.detail().isEmpty() ? Keys.owner(i.symbol()) : i.detail();
        return flow.program().supertypes(receiver).stream().anyMatch(t -> t.contains("Reactive"));
    }

    private Finding.Item finding(Method start, List<Caller> way) {
        var last = way.get(way.size() - 1);
        var evidence = new ArrayList<>(flow.describeCalls(way));
        evidence.add("`" + flow.nameOf(start)
                + "` runs on a thread of the event loop, and there are only about as many as the machine has cores");
        return Finding.Item.builder()
                .rule(rule)
                .key(last.method().key() + "#" + last.call().symbol())
                .message(flow.callName(last.call()) + " blocks the event loop, and other requests have to wait")
                .pos(flow.posOf(last.method(), last.call()))
                .evidence(evidence)
                .fix("use a reactive client, or `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`")
                .legitIf("it never takes more than a moment — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
