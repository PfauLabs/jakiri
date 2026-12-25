package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports paths in the configuration of Spring Security whose rule never applies, since an earlier path covers them.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ShadowedSecurityRule {
    private static final int MAX_STEPS = 50;
    private static final Set<String> MATCHERS = Set.of("requestMatchers", "antMatchers", "mvcMatchers", "pathMatchers");
    private static final Set<String> DECISIONS = Set.of(
            "access",
            "anonymous",
            "authenticated",
            "denyAll",
            "fullyAuthenticated",
            "hasAnyAuthority",
            "hasAnyRole",
            "hasAuthority",
            "hasRole",
            "permitAll");

    /// Some paths and who may ask for them.
    ///
    /// @param verb the HTTP method, or an empty string for all of them
    private record Entry(Instruction call, String verb, List<String> paths, String decision) {}

    /// A path whose rule never applies, and the one before it that covers it.
    private record Shadowed(Entry entry, String path, Entry earlier, String cover) {
        String name() {
            return "`" + (entry.verb().isEmpty() ? "" : entry.verb() + " ") + path + "`";
        }
    }

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Method method;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var flow = program.flow();
        for (var method : flow.reportableMethods()) {
            new ShadowedSecurityRule(flow, rule, method).check(findings);
        }
        return findings;
    }

    private void check(List<Finding.Item> findings) {
        Map<Integer, List<Entry>> byRegistry = new TreeMap<>();
        for (var call : method.code()) {
            if (isMatcher(call)) {
                var entry = entry(call);
                if (entry != null) {
                    byRegistry
                            .computeIfAbsent(registry(call), k -> new ArrayList<>())
                            .add(entry);
                }
            }
        }
        for (var entries : byRegistry.values()) {
            // Moving one line down brings back all the rules behind it.
            var byCover = new LinkedHashMap<String, List<Shadowed>>();
            for (var later = 1; later < entries.size(); later++) {
                for (var shadowed : shadowed(entries.get(later), entries.subList(0, later))) {
                    byCover.computeIfAbsent(shadowed.cover(), k -> new ArrayList<>())
                            .add(shadowed);
                }
            }
            byCover.values().forEach(all -> findings.add(finding(all)));
        }
    }

    private static List<Shadowed> shadowed(Entry entry, List<Entry> before) {
        var result = new ArrayList<Shadowed>();
        for (var path : entry.paths()) {
            for (var earlier : before) {
                var isSameVerb = earlier.verb().isEmpty() || earlier.verb().equals(entry.verb());
                var cover = earlier.paths().stream()
                        .filter(p -> covers(p, path))
                        .findFirst()
                        .orElse(null);
                if (isSameVerb && cover != null) {
                    if (!earlier.decision().equals(entry.decision())) {
                        result.add(new Shadowed(entry, path, earlier, cover));
                    }
                    // Only the first path that fits counts.
                    break;
                }
            }
        }
        return result;
    }

    private static boolean isMatcher(Instruction call) {
        return call.op() == Op.CALL
                && MATCHERS.contains(call.name())
                && call.symbol().startsWith("org.springframework.security.config.");
    }

    private @Nullable Entry entry(Instruction call) {
        var verb = "";
        var paths = new ArrayList<String>();
        for (var argument : call.args().subList(1, call.args().size())) {
            var origin = flow.onlyOrigin(method, argument);
            if (origin != null
                    && origin.op() == Op.GET_FIELD
                    && Keys.owner(origin.symbol()).equals("org.springframework.http.HttpMethod")) {
                verb = Keys.member(origin.symbol());
                continue;
            }
            var texts = flow.strings(method, argument);
            if (texts == null) {
                return null;
            }
            paths.addAll(texts);
        }
        var decision = decision(call);
        return decision == null || paths.isEmpty() ? null : new Entry(call, verb, paths, decision);
    }

    /// Who may ask for the paths, as the source says it, or null if the chain goes on in another way.
    private @Nullable String decision(Instruction matcher) {
        for (var i : method.code()) {
            if (i.op() == Op.CALL
                    && DECISIONS.contains(i.name())
                    && matcher.equals(flow.onlyOrigin(method, i.arg(0)))) {
                var arguments = new ArrayList<String>();
                for (var argument : i.args().subList(1, i.args().size())) {
                    var texts = flow.strings(method, argument);
                    arguments.add(texts == null ? "..." : String.join(", ", texts));
                }
                return i.name() + "(" + String.join(", ", arguments) + ")";
            }
        }
        return null;
    }

    /// The register at the start of the chain of calls, which is the same for all paths of one configuration.
    private int registry(Instruction call) {
        var register = call.arg(0);
        for (var steps = 0; steps < MAX_STEPS; steps++) {
            var origin = flow.onlyOrigin(method, register);
            if (origin == null || origin.op() != Op.CALL) {
                return register;
            }
            register = origin.arg(0);
        }
        return register;
    }

    /// Whether each path that fits the second pattern also fits the first one.
    static boolean covers(String wide, String narrow) {
        var a = wide.split("/", -1);
        var b = narrow.split("/", -1);
        for (var at = 0; at < a.length; at++) {
            if (a[at].equals("**")) {
                return at == a.length - 1;
            }
            if (at >= b.length || b[at].equals("**")) {
                return false;
            }
            var isAny = a[at].equals("*") || a[at].matches("\\{\\w+}");
            if (!a[at].equals(b[at]) && !(isAny && !b[at].isEmpty())) {
                return false;
            }
        }
        return a.length == b.length;
    }

    /// The place of the path, since the call itself starts where the whole chain does.
    private Pos placeOf(Instruction call, String path) {
        return method.code().stream()
                .filter(i -> i.op() == Op.CONSTANT
                        && i.symbol().equals(path)
                        && i.start() >= call.start()
                        && i.end() <= call.end())
                .reduce((first, last) -> last)
                .map(i -> flow.posOf(method, i))
                .orElseGet(() -> flow.posOf(method, call.end() - 1, call.end()));
    }

    private Finding.Item finding(List<Shadowed> all) {
        var first = all.get(0);
        var entry = first.entry();
        var earlier = first.earlier();
        var cover = first.cover();
        var evidence = new ArrayList<String>();
        evidence.add("`" + cover + "` says `" + earlier.decision() + "` ("
                + placeOf(earlier.call(), cover).location() + ")");
        evidence.add("Spring Security takes the first path that fits");
        if (all.size() > 1) {
            evidence.add("the same goes for "
                    + all.stream().skip(1).map(Shadowed::name).collect(Collectors.joining(", ")));
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + entry.verb() + first.path())
                .message("`" + entry.decision() + "` never applies to " + first.name() + ", since `" + cover
                        + "` before it already does")
                .pos(placeOf(entry.call(), first.path()))
                .evidence(evidence)
                .fix("put the rule for `" + cover + "` behind the more exact paths")
                .legitIf("the first rule is the one that counts, and this one can go — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}
