package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports cache keys that leave out a parameter which the result depends on.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class CacheKeyRule {
    private static final String CACHEABLE = "org.springframework.cache.annotation.Cacheable";

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new CacheKeyRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() != DeclKind.METHOD || method.params().size() < 2) {
                continue;
            }
            for (var annotation : method.annotations()) {
                var key = annotation.fqName().equals(CACHEABLE)
                        ? String.join(" ", annotation.attrStrings().getOrDefault("key", List.of()))
                        : "";
                // A parameter named `cacheKey` holds what the caller has put together.
                if (!key.contains("#")
                        || key.contains("#root")
                        || key.toLowerCase(Locale.ROOT).contains("key")) {
                    continue;
                }
                var whole = key + " " + String.join(" ", annotation.stringArgs());
                method.params().stream()
                        .filter(p -> !isIn(whole, p) && check.isUsed(method, p))
                        .findFirst()
                        .ifPresent(p -> findings.add(check.finding(method, key, p)));
            }
        }
        var occurrences = new OccurrenceCounter();
        for (var missing : new ComputedCacheKeys(check.flow).find()) {
            findings.add(check.computed(missing, occurrences));
        }
        return findings;
    }

    private Finding.Item computed(ComputedCacheKeys.Missing missing, OccurrenceCounter occurrences) {
        var method = missing.method();
        var from = missing.from();
        var name = flow.valueName(method, missing.value());
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + name.replace("`", "")))
                .message("the cache key leaves out " + name + ", so another value gets the cached result")
                .pos(flow.posOf(method, missing.lookup()))
                .evidence(List.of(
                        "the key is " + flow.valueName(method, missing.lookup().arg(1))
                                + ", but the result also depends on " + name,
                        from == null
                                ? "`" + flow.nameOf(method) + "` gets the two from outside" + flow.at(method)
                                : "`" + flow.nameOf(from.method()) + "` passes a value that the key does not tell"
                                        + flow.at(from.method(), from.call())))
                .fix("make " + name + " a part of the key, for example with a record of both")
                .legitIf(name + " is always the same for a key — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private static boolean isIn(String expression, ParamFact parameter) {
        return Pattern.compile("#(?:" + Pattern.quote(parameter.name()) + "|[pa]" + parameter.index() + ")\\b")
                .matcher(expression)
                .find();
    }

    private boolean isUsed(DeclFact method, ParamFact parameter) {
        var code = flow.program().method(method.key());
        if (code == null) {
            return false;
        }
        var index = parameter.index() + (code.hasReceiver() ? 1 : 0);
        return index < code.parameters().size()
                && code.code().stream()
                        .anyMatch(i -> i.args().contains(code.parameters().get(index)));
    }

    private Finding.Item finding(DeclFact method, String key, ParamFact missing) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + missing.name())
                .message("the cache key leaves out `" + missing.name() + "`, so another value gets the cached result")
                .pos(method.pos())
                .evidence(List.of(
                        "the key is `" + key + "`",
                        "`" + method.name() + "` uses `" + missing.name() + "` for its result"))
                .fix("put `#" + missing.name() + "` into the key, or leave the key out to use all parameters")
                .legitIf("the parameter does not change the result — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
