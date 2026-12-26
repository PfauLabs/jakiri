package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports requests to other servers that wait forever if no answer comes.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class MissingTimeoutRule {
    /// A client that waits forever unless it is told otherwise.
    ///
    /// @param method the start of the key of what makes it
    /// @param settings the methods that set a limit
    private record Client(String method, Set<String> settings, String fix) {}

    private static final List<Client> CLIENTS = List.of(
            new Client(
                    "java.net.http.HttpRequest.Builder#build(",
                    Set.of("timeout", "orTimeout", "completeOnTimeout"),
                    "call `timeout(...)` on the builder of the request"),
            new Client(
                    "java.net.URL#openStream(",
                    Set.of(),
                    "use `openConnection()` with `setConnectTimeout` and `setReadTimeout`"),
            new Client(
                    "java.net.URL#openConnection(",
                    Set.of("setReadTimeout"),
                    "call `setConnectTimeout` and `setReadTimeout` on the connection"),
            new Client(
                    "org.springframework.web.client.RestTemplate#<init>()",
                    Set.of("setRequestFactory", "setReadTimeout"),
                    "take one from `RestTemplateBuilder` with `connectTimeout` and `readTimeout`"),
            new Client(
                    "org.springframework.web.client.RestClient#create(",
                    Set.of("setReadTimeout"),
                    "give the builder a `requestFactory` with a read timeout"),
            new Client(
                    "org.apache.http.impl.client.HttpClients#createDefault(",
                    Set.of("setSocketTimeout", "setConfig"),
                    "use `HttpClients.custom()` with a `RequestConfig` that has a socket timeout"));

    private static final String URL = "java.net.URL";
    private static final int MAX_STEPS = 4;

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    /// Whether a component of a record or a parameter always holds such an address, by the names of both.
    private final Map<String, Boolean> resources = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new MissingTimeoutRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                for (var client : CLIENTS) {
                    if ((i.isCall() || i.op() == Op.NEW)
                            && i.symbol().startsWith(client.method())
                            && !check.isLimited(method, i, client)
                            && !check.isResource(method, i)) {
                        findings.add(check.finding(method, i, client, occurrences));
                    }
                }
            }
        }
        return findings;
    }

    /// Whether the address is that of a file in the program itself.
    private boolean isResource(Method method, Instruction made) {
        if (!made.symbol().startsWith(URL + "#")) {
            return false;
        }
        if (made.op() == Op.NEW && made.args().size() == 1) {
            return false;
        }
        // The caller knows what the address is.
        return flow.functions().origins(method, made.arg(0)).isEmpty() || isFromResource(method, made.arg(0), 0);
    }

    /// Follows an address through `getResources().nextElement()` and through the records of the program that hold it.
    private boolean isFromResource(Method method, int register, int depth) {
        var origins = flow.functions().origins(method, register);
        if (origins.isEmpty()) {
            return isResourceGiven(method, CodeFlow.parameterIn(method, register));
        }
        return depth < MAX_STEPS
                && origins.stream()
                        .anyMatch(o -> o.name().toLowerCase(Locale.ROOT).contains("resource")
                                || (!o.args().isEmpty() && isResource(method, o))
                                || (o.isCall()
                                        && o.symbol().startsWith("java.util.")
                                        && !o.args().isEmpty()
                                        && isFromResource(method, o.arg(0), depth + 1))
                                || (o.args().size() == 1 && o.type().equals(URL) && isResourceIn(o)));
    }

    /// Whether all the calls of a method give it the address of such a file.
    private boolean isResourceGiven(Method method, int parameter) {
        if (parameter < 0) {
            return false;
        }
        var key = method.key() + " " + parameter;
        var known = resources.get(key);
        if (known != null) {
            return known;
        }
        // A method that calls itself says nothing new.
        resources.put(key, true);
        var calls = flow.program().callers(method).stream()
                .filter(c -> flow.isReportable(c.method()))
                .toList();
        var result = !calls.isEmpty()
                && calls.stream().allMatch(c -> {
                    var argument = c.call().argumentFor(parameter);
                    return argument != Instruction.NONE && isFromResource(c.method(), argument, 0);
                });
        resources.put(key, result);
        return result;
    }

    /// Whether all the records that the program makes hold the address of such a file where this one is read.
    private boolean isResourceIn(Instruction read) {
        var type = read.receiverType();
        var known = resources.get(type + " " + read.name());
        if (known != null) {
            return known;
        }
        // One that is made of another one of the same class says nothing new.
        resources.put(type + " " + read.name(), true);
        var components = program.declsByOwner.getOrDefault(type, List.of()).stream()
                .filter(m -> m.decl().isInstanceField())
                .sorted(Comparator.comparing(m -> m.decl().pos()))
                .map(m -> m.decl().name())
                .toList();
        var owner = program.declsByKey.get(type);
        var index = owner != null && owner.decl().kind() == DeclKind.RECORD ? components.indexOf(read.name()) : -1;
        var made = new ArrayList<Boolean>();
        for (var method : flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.op() == Op.NEW && i.type().equals(type)) {
                    made.add(index >= 0 && index < i.args().size() && isFromResource(method, i.arg(index), 0));
                }
            }
        }
        var result = !made.isEmpty() && !made.contains(false);
        resources.put(type + " " + read.name(), result);
        return result;
    }

    /// Whether something sets a limit: the method, or another one that has the object.
    private boolean isLimited(Method method, Instruction made, Client client) {
        if (method.code().stream().anyMatch(i -> client.settings().contains(i.name()))) {
            return true;
        }
        if (made.symbol().contains("Builder#build(")) {
            // The builder of someone else may have a limit already.
            return !isMadeHere(method, made.arg(0), 0);
        }
        return method.code().stream()
                .filter(i -> i.args().contains(made.to()) || i.op() == Op.SET_FIELD)
                .flatMap(i -> flow.program().allTargets(i).stream())
                .anyMatch(target ->
                        target.code().stream().anyMatch(i -> client.settings().contains(i.name())));
    }

    private boolean isMadeHere(Method method, int builder, int depth) {
        var origin = flow.onlyOrigin(method, builder);
        if (origin == null || depth > 12) {
            return false;
        }
        if (origin.name().equals("newBuilder")) {
            return origin.args().isEmpty() || !origin.symbol().contains("HttpRequest,");
        }
        return origin.symbol().startsWith("java.net.http.HttpRequest.Builder#")
                && isMadeHere(method, origin.arg(0), depth + 1);
    }

    private Finding.Item finding(Method method, Instruction made, Client client, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + made.symbol()))
                .message("this request may wait forever, since nothing limits how long the answer can take")
                .pos(flow.posOf(method, made))
                .evidence(List.of(
                        flow.callName(made) + " has no limit of its own",
                        "a server that takes the request and never answers blocks the thread for good"))
                .fix(client.fix())
                .legitIf("the answer is a stream that stays open on purpose — suppress with `" + rule.suppression()
                        + "`")
                .build();
    }
}
