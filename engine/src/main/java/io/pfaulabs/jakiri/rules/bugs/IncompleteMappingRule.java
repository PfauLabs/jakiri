package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Reports methods that fill one object from another property by property and miss one that both have.
public final class IncompleteMappingRule {
    /// Properties that each object has for itself, which the database or its library often fills.
    private static final Set<String> OF_ITS_OWN = Set.of(
            "createdat",
            "createdate",
            "createdon",
            "createtime",
            "creationdate",
            "deleted",
            "id",
            "modifiedat",
            "updatedat",
            "updatedate",
            "updatedon",
            "updatetime",
            "version");

    private static final int MIN_COPIED = 5;
    private static final double MIN_SHARE = 0.8;
    private static final String TO_BUILDER = "tobuilder";

    /// What a method copies from objects of one type to those of another.
    private record Mapping(String source, String target) implements Comparable<Mapping> {
        @Override
        public int compareTo(Mapping other) {
            var bySource = source.compareTo(other.source);
            return bySource != 0 ? bySource : target.compareTo(other.target);
        }
    }

    private final CodeFlow flow;
    private final Rules.Rule rule;
    /// The methods that set and get a property, by the class and the name of the property.
    private final Map<String, Map<String, Method>> setters = new HashMap<>();

    private final Map<String, Map<String, Method>> getters = new HashMap<>();

    private IncompleteMappingRule(CodeFlow flow, Rules.Rule rule) {
        this.flow = flow;
        this.rule = rule;
        for (var method : flow.program().methods()) {
            if (method.hasReceiver() && !method.isConstructor() && !method.isAbstract()) {
                var property = CodeFlow.propertyOf(method.name());
                if (method.parameters().size() == 2 && isSetter(method)) {
                    setters.computeIfAbsent(method.owner(), k -> new TreeMap<>())
                            .putIfAbsent(property, method);
                } else if (method.parameters().size() == 1 && isGetter(method)) {
                    getters.computeIfAbsent(method.owner(), k -> new TreeMap<>())
                            .putIfAbsent(property, method);
                }
            }
        }
    }

    /// A property that both have and the method leaves out.
    private record Missed(String property, Method getter, Method setter) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new IncompleteMappingRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            check.check(method, findings);
        }
        return findings;
    }

    private void check(Method method, List<Finding.Item> findings) {
        var copied = new TreeMap<Mapping, Set<String>>();
        var used = new TreeSet<String>();
        for (var i : method.code()) {
            if (i.op() != Op.GET_FIELD && !i.isCall()) {
                continue;
            }
            var property = CodeFlow.propertyOf(i.name());
            used.add(property);
            var target = i.op() == Op.CALL && i.args().size() == 2 ? Keys.owner(i.symbol()) : "";
            if (setters.getOrDefault(target, Map.of()).containsKey(property)) {
                var source = sourceOf(method, i.arg(1), property);
                if (source != null && !source.equals(target)) {
                    copied.computeIfAbsent(new Mapping(source, target), k -> new TreeSet<>())
                            .add(property);
                }
            }
        }
        if (used.contains(TO_BUILDER)) {
            // The builder starts with everything that the object had.
            return;
        }
        copied.forEach((mapping, names) -> {
            var missed = missed(mapping, used);
            if (names.size() >= MIN_COPIED
                    && names.size() >= MIN_SHARE * (names.size() + missed.size())
                    && !missed.isEmpty()) {
                missed.removeIf(m -> isSetByCaller(method, m.setter()));
                missed.forEach(m -> findings.add(finding(method, mapping, m, names.size())));
            }
        });
    }

    /// The class of the object that the register holds the property of, or null.
    private @Nullable String sourceOf(Method method, int register, String property) {
        var origin = flow.onlyOrigin(method, register);
        if (origin == null || !CodeFlow.propertyOf(origin.name()).equals(property)) {
            return null;
        }
        var isRead =
                origin.op() == Op.GET_FIELD || (origin.isCall() && origin.args().size() == 1);
        var owner = Keys.owner(origin.symbol());
        return isRead && getters.containsKey(owner) ? owner : null;
    }

    private List<Missed> missed(Mapping mapping, Set<String> used) {
        var result = new ArrayList<Missed>();
        var readable = getters.getOrDefault(mapping.source(), Map.of());
        setters.getOrDefault(mapping.target(), Map.of()).forEach((property, setter) -> {
            var getter = readable.get(property);
            if (getter != null
                    && !OF_ITS_OWN.contains(property)
                    && !used.contains(property)
                    && !flow.isDeprecated(getter.key())
                    && !flow.isDeprecated(setter.key())
                    && getter.returnType().equals(parameterType(setter))) {
                result.add(new Missed(property, getter, setter));
            }
        });
        return result;
    }

    /// Whether a caller fills the property in itself once it has the result.
    private boolean isSetByCaller(Method method, Method setter) {
        return flow.program().callers(method).stream()
                .anyMatch(c -> c.method().code().stream()
                        .anyMatch(i -> i.symbol().equals(setter.key())
                                && i.end() > c.call().end()));
    }

    private static boolean isSetter(Method method) {
        return method.returnType().equals("void") || method.returnType().equals(method.owner());
    }

    /// Whether the method hands out the field of its name, rather than something that it works out.
    private static boolean isGetter(Method method) {
        return !method.returnType().equals("void")
                && method.code().size() <= 3
                && method.code().stream()
                        .anyMatch(i -> i.op() == Op.GET_FIELD
                                && CodeFlow.propertyOf(i.name()).equals(CodeFlow.propertyOf(method.name())));
    }

    /// `maxSize` for `getMaxSize`.
    private static String displayName(String getter) {
        var start = getter.length() - CodeFlow.propertyOf(getter).length();
        return Character.toLowerCase(getter.charAt(start)) + getter.substring(start + 1);
    }

    private static String parameterType(Method method) {
        return method.locals().stream()
                .filter(l -> l.register() == method.parameters().get(1))
                .map(Method.Local::type)
                .findFirst()
                .orElse("");
    }

    private Finding.Item finding(Method method, Mapping mapping, Missed missed, int copied) {
        var name = displayName(missed.getter().name());
        var evidence = Stream.of(missed.getter(), missed.setter())
                .map(m -> "`" + flow.nameOf(m) + "`" + flow.at(m))
                .toList();
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + mapping.target() + "#" + missed.property())
                .message("`" + flow.nameOf(method) + "` copies " + copied + " properties of `"
                        + Program.simpleName(mapping.source()) + "` to `" + Program.simpleName(mapping.target())
                        + "` but not `" + name + "`, which both have")
                .pos(flow.posOf(method, method.start(), method.end()))
                .evidence(evidence)
                .fix("copy `" + name + "` too, or say in a comment why it is left out")
                .legitIf("the target is meant to go without it — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
