package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports caches that keep the old data forever, although the program changes it.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class StaleCacheRule {
    private static final String PACKAGE = "org.springframework.cache.annotation.";
    /// Settings and calls that let the entries of a cache run out, or keep the caches in a file that jakiri does not
    /// read.
    private static final Pattern LIMITED =
            Pattern.compile("(?i).*(?:time-to-live|timetolive|expire|entryttl|jcache|ehcache|#ttl\\().*");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new StaleCacheRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        if (check.isLimited()) {
            return findings;
        }
        var cleared = check.cleared();
        for (var method : check.flow.reportableMethods()) {
            var declaration = check.flow.components().declaration(method.key());
            var names = declaration == null ? Set.<String>of() : namesIn(declaration, "Cacheable");
            if (declaration != null && !names.isEmpty() && names.stream().noneMatch(cleared::contains)) {
                var read = check.flow.remote().way(method, Kind.DATABASE);
                var change = read.isEmpty() ? null : check.changeOf(read.get(read.size() - 1));
                if (change != null) {
                    findings.add(check.finding(declaration, names.iterator().next(), read, change));
                }
            }
        }
        return findings;
    }

    private boolean isLimited() {
        return program.facts.config().stream()
                        .anyMatch(e -> e.key().contains("cache")
                                && LIMITED.matcher(e.key() + "=" + e.value()).matches())
                || flow.program().methods().stream()
                        .flatMap(m -> m.code().stream())
                        .anyMatch(i -> i.isCall()
                                && !i.symbol().startsWith("java.")
                                && LIMITED.matcher(i.symbol()).matches());
    }

    /// The names of the caches that something empties or fills anew.
    private Set<String> cleared() {
        var result = new TreeSet<String>();
        for (var entry : program.prodDecls) {
            for (var annotation : List.of("CacheEvict", "CachePut", "Caching")) {
                result.addAll(namesIn(entry.decl(), annotation));
            }
        }
        for (var method : flow.program().methods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL && i.name().equals("getCache") && i.args().size() == 2) {
                    var names = flow.strings(method, i.arg(1));
                    result.addAll(names == null ? List.of() : names);
                }
            }
        }
        return result;
    }

    private static Set<String> namesIn(DeclFact declaration, String annotation) {
        var result = new TreeSet<String>();
        for (var found : declaration.annotations()) {
            if (found.fqName().equals(PACKAGE + annotation)) {
                (annotation.equals("Caching") ? found.stringArgs().stream() : names(found)).forEach(result::add);
            }
        }
        return result;
    }

    private static Stream<String> names(AnnotationFact annotation) {
        return Stream.of("value", "cacheNames")
                .flatMap(n -> annotation.attrStrings().getOrDefault(n, List.of()).stream());
    }

    /// A request that changes what the call reads: the same repository, asked to write. Null if there is none.
    private @Nullable Caller changeOf(Caller read) {
        var store = read.call().receiverType();
        var type = flow.program().type(store);
        if (type == null || !type.isInProgram()) {
            return null;
        }
        for (Method method : flow.reportableMethods()) {
            if (flow.components().runsPerRequest(method)) {
                for (var i : method.code()) {
                    var step = new Caller(method, i);
                    if (i.op() == Op.CALL
                            && i.receiverType().equals(store)
                            && flow.remote().kindOf(i) == Kind.DATABASE
                            && Remote.isWrite(List.of(step))) {
                        return step;
                    }
                }
            }
        }
        return null;
    }

    private Finding.Item finding(DeclFact cached, String name, List<Caller> read, Caller change) {
        var evidence = new ArrayList<>(flow.describeCalls(read));
        evidence.add("`" + flow.nameOf(change.method()) + "` changes the same data"
                + flow.at(change.method(), change.call()));
        evidence.add("nothing has `@CacheEvict(\"" + name + "\")`, and no setting lets the entries run out");
        return Finding.Item.builder()
                .rule(rule)
                .key(cached.key())
                .message("`" + name + "` keeps the old result until the next restart, although the data changes")
                .pos(cached.pos())
                .evidence(evidence)
                .fix("put `@CacheEvict(cacheNames = \"" + name + "\", allEntries = true)` on `"
                        + flow.nameOf(change.method()) + "`, or let the entries run out after a while")
                .legitIf("the cache is configured outside of the program — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
