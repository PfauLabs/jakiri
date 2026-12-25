package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** Finds copies made through a builder that gets the properties of the original one by one and misses one. */
final class BuilderCopies {
    private static final int MIN_COPIED = 4;
    private static final double MIN_SHARE = 0.75;

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    /** The names of the methods with one parameter by their class, for builders. */
    private final Map<String, Set<String>> setters = new HashMap<>();
    /** The type that the {@code build()} of a class makes. */
    private final Map<String, String> built = new HashMap<>();
    /** The calls of a method, by its key. */
    private final Map<String, List<Site>> calls = new HashMap<>();

    private record Site(Method method, Instruction call) {}

    BuilderCopies(Program program, Rules.Rule rule) {
        this.program = program;
        this.flow = program.flow();
        this.rule = rule;
        for (var method : flow.program().methods()) {
            if (method.hasReceiver() && !method.isConstructor()) {
                var parameters = method.parameters().size() - 1;
                if (parameters == 1) {
                    setters.computeIfAbsent(method.owner(), k -> new TreeSet<>())
                            .add(propertyOf(method.name()));
                } else if (parameters == 0 && method.name().startsWith("build")) {
                    built.put(method.owner(), method.returnType());
                }
            }
            for (var i : method.code()) {
                if (i.isCall()) {
                    calls.computeIfAbsent(i.symbol(), k -> new ArrayList<>()).add(new Site(method, i));
                }
            }
        }
    }

    List<Finding.Item> find() {
        var findings = new ArrayList<Finding.Item>();
        for (var method : flow.reportableMethods()) {
            // What the builder gets, by the builder's class.
            Map<String, Set<String>> given = new TreeMap<>();
            Map<String, Set<String>> copied = new TreeMap<>();
            var used = new TreeSet<String>();
            for (var call : method.code()) {
                if (call.op() == Op.GET_FIELD
                        || (call.op() == Op.CALL && call.args().size() == 1)) {
                    // The builder may call it by another name, as in `rawPhotos(photos)`.
                    used.add(propertyOf(call.name()));
                }
                if (call.op() == Op.CALL && call.args().size() == 2) {
                    var builder = call.symbol().substring(0, call.symbol().indexOf('#'));
                    var target = built.get(builder);
                    if (target != null) {
                        var property = propertyOf(call.name());
                        given.computeIfAbsent(builder, k -> new TreeSet<>()).add(property);
                        if (property.equals(propertyRead(method, call.arg(1), target))) {
                            copied.computeIfAbsent(builder, k -> new TreeSet<>())
                                    .add(property);
                        }
                    }
                }
            }
            copied.forEach((builder, names) -> {
                used.addAll(given.getOrDefault(builder, Set.of()));
                var missed = missed(builder, used);
                if (names.size() >= MIN_COPIED && names.size() >= MIN_SHARE * (names.size() + missed.size())) {
                    missed.forEach(property -> report(method, builder, property, names.size(), findings));
                }
            });
        }
        return findings;
    }

    /** The property of an object of {@code type} that the register holds, or null. */
    private @Nullable String propertyRead(Method method, int register, String type) {
        var origins = flow.functions().origins(method, register);
        if (origins.size() != 1) {
            return null;
        }
        var origin = origins.get(0);
        var isGetter = origin.op() == Op.CALL && origin.args().size() == 1;
        var owner = origin.symbol().substring(0, Math.max(0, origin.symbol().indexOf('#')));
        return (isGetter || origin.op() == Op.GET_FIELD)
                        && (flow.program().isSubtype(type, owner)
                                || flow.program().isSubtype(owner, type))
                ? propertyOf(origin.name())
                : null;
    }

    private List<String> missed(String builder, Set<String> used) {
        var type = built.get(builder);
        var settable = setters.getOrDefault(builder, Set.of());
        return program.declsByOwner.getOrDefault(type, List.of()).stream()
                .map(Program.DeclEntry::decl)
                .filter(d -> (d.kind() == DeclKind.FIELD || d.kind() == DeclKind.RECORD_COMPONENT)
                        && d.annotations().stream().noneMatch(a -> a.fqName().equals("java.lang.Deprecated")))
                .map(DeclFact::name)
                .distinct()
                .filter(name -> {
                    var property = propertyOf(name);
                    return settable.contains(property)
                            && !used.contains(property)
                            && !LossyCopyRule.FRESH_NAMES.contains(property);
                })
                .toList();
    }

    /** {@code name} for {@code name}, {@code getName}, {@code isName}, {@code setName} and {@code withName}. */
    private static String propertyOf(String member) {
        for (var prefix : List.of("get", "set", "with", "is")) {
            if (member.length() > prefix.length()
                    && member.startsWith(prefix)
                    && Character.isUpperCase(member.charAt(prefix.length()))) {
                return member.substring(prefix.length()).toLowerCase(Locale.ROOT);
            }
        }
        return member.toLowerCase(Locale.ROOT);
    }

    private void report(Method method, String builder, String property, int copied, List<Finding.Item> findings) {
        var type = built.getOrDefault(builder, builder);
        var reads = sites(type, builder, type, property, 1, method);
        if (reads.isEmpty()) {
            return;
        }
        var evidence = new ArrayList<String>();
        // There is no such place for a property that only JSON or a database fills in.
        sites(builder, builder, type, property, 2, method).stream()
                .limit(1)
                .forEach(s -> evidence.add("`" + property + "` is set at " + locationOf(s)));
        evidence.add("`" + property + "` is read at " + locationOf(reads.get(0)) + ", where a copy has the default");
        findings.add(Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + property)
                .message("`" + flow.nameOf(method) + "` copies " + copied + " properties of `"
                        + Program.simpleName(type) + "` into its builder but not `" + property + "`")
                .pos(flow.posOf(method, method.start(), method.end()))
                .evidence(evidence)
                .fix("copy `" + property + "` too, or say in a comment why a copy starts without it")
                .legitIf("a copy is meant to start without it — suppress with `" + rule.suppression() + "`")
                .build());
    }

    private String locationOf(Site site) {
        return flow.posOf(site.method(), site.call()).location();
    }

    /** Calls of the setter or the getter of a property by other classes than the two. */
    private List<Site> sites(String owner, String builder, String type, String property, int args, Method except) {
        var found = new ArrayList<Site>();
        for (var method : flow.program().methods()) {
            if (method.owner().equals(owner)
                    && propertyOf(method.name()).equals(propertyOf(property))
                    && method.parameters().size() == args) {
                calls.getOrDefault(method.key(), List.of()).stream()
                        .filter(s -> !s.method().key().equals(except.key())
                                && !s.method().owner().equals(builder)
                                && !s.method().owner().equals(type))
                        .forEach(found::add);
            }
        }
        return Collections.unmodifiableList(found);
    }
}
