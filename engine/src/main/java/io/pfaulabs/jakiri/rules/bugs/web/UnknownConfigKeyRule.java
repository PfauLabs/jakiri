package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.ConfigEntry;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports keys in `application.yml` that no property of the matching `@ConfigurationProperties` class takes.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnknownConfigKeyRule {
    private static final String PROPERTIES = "org.springframework.boot.context.properties.ConfigurationProperties";

    /// Settings that Spring Boot reads as well, so that a class of the program does not know all of them.
    private static final Pattern OF_SPRING = Pattern.compile("(?:spring|server|management|logging)(?:\\..*)?");

    private final Program program;
    private final Rules.Rule rule;
    /// The classes that take the keys below a prefix.
    private final Map<String, List<DeclFact>> byPrefix = new TreeMap<>();
    /// Everything that looks like a key in the code or in a value of the configuration.
    private final Set<String> mentioned = new TreeSet<>();

    /// A key that a class does not know, with the names that it does know.
    ///
    /// @param path the key up to the part that is not known
    /// @param rest that part and what comes below it
    private record Unknown(DeclFact type, String path, List<String> rest, Set<String> known) {
        String name() {
            return rest.get(0);
        }
    }

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnknownConfigKeyRule(program, rule);
        check.collect();
        var findings = new ArrayList<Finding.Item>();
        var reported = new TreeSet<String>();
        if (check.byPrefix.isEmpty()) {
            return findings;
        }
        for (var entry : program.facts.config()) {
            if (entry.value().isEmpty() && check.isParent(entry)) {
                continue;
            }
            var unknown = check.unknownIn(entry);
            // The profiles often repeat a key, and a whole part of the file may be in the wrong place.
            if (unknown != null && !check.isMentioned(entry) && reported.add(unknown.path())) {
                findings.add(check.finding(entry, unknown));
            }
        }
        return findings;
    }

    private boolean isParent(ConfigEntry entry) {
        return program.facts.config().stream()
                .anyMatch(e -> e.pos().file().equals(entry.pos().file())
                        && (e.key().startsWith(entry.key() + ".") || e.key().startsWith(entry.key() + "[]")));
    }

    private void collect() {
        for (var entry : program.declsByKey.values()) {
            if (entry.unit().isTest()) {
                continue;
            }
            // Generated classes read settings as well.
            for (var annotation : entry.decl().annotations()) {
                if (annotation.fqName().equals(PROPERTIES)) {
                    var type = typeOf(entry.decl());
                    var prefix = prefix(annotation);
                    if (type != null
                            && !prefix.isEmpty()
                            && !OF_SPRING.matcher(prefix).matches()) {
                        byPrefix.computeIfAbsent(prefix, k -> new ArrayList<>()).add(type);
                    }
                }
                annotation.stringArgs().forEach(this::mention);
                if (annotation.simpleName().equals("ConditionalOnProperty")) {
                    var prefix = String.join("", annotation.attrStrings().getOrDefault("prefix", List.of()));
                    annotation.stringArgs().forEach(name -> mention(prefix + "." + name));
                }
            }
            for (var parameter : entry.decl().params()) {
                parameter.annotations().forEach(a -> a.stringArgs().forEach(this::mention));
            }
        }
        for (var method : program.flow().program().methods()) {
            method.code().stream()
                    .filter(i -> i.type().equals("java.lang.String"))
                    .forEach(i -> mention(i.symbol()));
        }
        program.facts.config().forEach(e -> mention(e.value()));
    }

    private void mention(String text) {
        if (text.contains(".")) {
            mentioned.add(normalized(text));
        }
    }

    private boolean isMentioned(ConfigEntry entry) {
        var key = normalized(entry.key());
        return mentioned.stream().anyMatch(text -> text.contains(key));
    }

    private static String prefix(AnnotationFact annotation) {
        for (var name : List.of("prefix", "value")) {
            var texts = annotation.attrStrings().getOrDefault(name, List.of());
            if (texts.size() == 1) {
                return normalized(texts.get(0));
            }
        }
        return "";
    }

    /// The class with the annotation, or the one that a bean method with it returns.
    private @Nullable DeclFact typeOf(DeclFact annotated) {
        if (Program.isTypeDecl(annotated.kind())) {
            return annotated;
        }
        return annotated.returnType() == null
                ? null
                : declaration(annotated.returnType().fqName());
    }

    private @Nullable DeclFact declaration(String type) {
        var entry = program.declsByKey.get(type);
        return entry == null ? null : entry.decl();
    }

    /// `my-app.retryCount` and `my-app.retry-count` are the same key.
    private static String normalized(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[-_]|\\[[^]]*]", "");
    }

    /// The first part of the key that no class with a fitting prefix knows, or null.
    private @Nullable Unknown unknownIn(ConfigEntry entry) {
        var key = normalized(entry.key());
        Unknown unknown = null;
        for (var candidate : byPrefix.entrySet()) {
            if (key.startsWith(candidate.getKey() + ".")) {
                var names =
                        List.of(key.substring(candidate.getKey().length() + 1).split("\\."));
                for (var type : candidate.getValue()) {
                    var found = unknownIn(type, candidate.getKey(), names);
                    if (found == null) {
                        return null;
                    }
                    unknown = found;
                }
            } else if (candidate.getKey().startsWith(key)) {
                return null;
            }
        }
        return unknown;
    }

    private @Nullable Unknown unknownIn(DeclFact type, String path, List<String> names) {
        var properties = properties(type);
        if (properties == null) {
            return null;
        }
        var name = names.get(0);
        if (!properties.containsKey(name)) {
            return new Unknown(type, path + "." + name, names, properties.keySet());
        }
        var next = properties.get(name);
        return next == null || names.size() == 1
                ? null
                : unknownIn(next, path + "." + name, names.subList(1, names.size()));
    }

    /// The properties of a class with their own classes, as far as the program has those, or null if a class outside of
    /// the program may add some.
    private @Nullable Map<String, @Nullable DeclFact> properties(DeclFact type) {
        var result = new TreeMap<String, @Nullable DeclFact>();
        if (type.kind() != DeclKind.CLASS && type.kind() != DeclKind.RECORD) {
            return null;
        }
        for (var name : program.flow().program().supertypes(type.key())) {
            var owner = declaration(name);
            if (owner == null) {
                if (name.startsWith("java.")) {
                    continue;
                }
                return null;
            }
            for (var member : program.declsByOwner.getOrDefault(name, List.of())) {
                var decl = member.decl();
                var property = decl.name();
                if (decl.kind() == DeclKind.METHOD
                        && decl.name().startsWith("set")
                        && decl.params().size() == 1) {
                    property = decl.name().substring("set".length());
                } else if (decl.kind() == DeclKind.CONSTRUCTOR) {
                    decl.params().forEach(p -> result.putIfAbsent(normalized(p.name()), null));
                    continue;
                } else if (decl.kind() != DeclKind.FIELD && decl.kind() != DeclKind.RECORD_COMPONENT) {
                    continue;
                }
                var value = decl.fieldType() == null
                        ? null
                        : declaration(decl.fieldType().fqName());
                if (value != null || !result.containsKey(normalized(property))) {
                    result.put(normalized(property), value);
                }
            }
        }
        return result.isEmpty() ? null : result;
    }

    private Finding.Item finding(ConfigEntry entry, Unknown unknown) {
        var type = "`" + unknown.type().name() + "`";
        var name = shown(entry, unknown);
        return Finding.Item.builder()
                .rule(rule)
                .key("config#" + entry.projectPath() + "#" + unknown.path())
                .message("nothing reads `" + name + "`, so "
                        + (name.equals(entry.key()) ? "this setting has" : "the settings below it have") + " no effect")
                .pos(entry.pos())
                .evidence(List.of(
                        type + " takes the settings here and has no such property ("
                                + unknown.type().pos().location() + ")",
                        "Spring Boot says nothing about a key that it does not know"))
                .fix(correction(unknown))
                .legitIf("another program reads the key — suppress with `# jakiri-ignore[" + rule.name()
                        + "]: <reason>`")
                .build();
    }

    /// The key as the file writes it, up to the part that is not known.
    private static String shown(ConfigEntry entry, Unknown unknown) {
        var parts = entry.key().split("\\.", -1);
        return String.join(
                ".", List.of(parts).subList(0, parts.length - unknown.rest().size() + 1));
    }

    private String correction(Unknown unknown) {
        var type = unknown.type();
        for (var known : unknown.known()) {
            if (isSimilar(known, unknown.name()) || known.startsWith(unknown.name())) {
                return "write `" + original(type, known) + "`";
            }
        }
        for (var other : byPrefix.entrySet()) {
            for (var candidate : other.getValue()) {
                if (other.getKey().endsWith("." + unknown.name())
                        && unknown.rest().size() > 1
                        && unknownIn(
                                        candidate,
                                        other.getKey(),
                                        unknown.rest().subList(1, unknown.rest().size()))
                                == null) {
                    return "move it to `" + other.getKey() + "`, which `" + candidate.name() + "` reads";
                }
                var properties = properties(candidate);
                if (properties != null
                        && properties.containsKey(unknown.name())
                        && unknownIn(candidate, other.getKey(), unknown.rest()) == null) {
                    return "move it to the settings of `" + candidate.name() + "`, which has this property";
                }
            }
        }
        return "remove the key, or add the property to `" + type.name() + "`";
    }

    /// The property in the words of the class.
    private String original(DeclFact type, String property) {
        return program.declsByOwner.getOrDefault(type.key(), List.of()).stream()
                .map(e -> e.decl().name())
                .filter(n -> normalized(n).equals(property))
                .findFirst()
                .orElse(property)
                .replaceAll("(?<=[a-z0-9])(?=[A-Z])", "-")
                .toLowerCase(Locale.ROOT);
    }

    /// Whether at most two letters are different.
    private static boolean isSimilar(String a, String b) {
        var previous = new int[b.length() + 1];
        for (var j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (var i = 1; i <= a.length(); i++) {
            var row = new int[b.length() + 1];
            row[0] = i;
            for (var j = 1; j <= b.length(); j++) {
                var change = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                row[j] = Math.min(change, Math.min(previous[j], row[j - 1]) + 1);
            }
            previous = row;
        }
        return previous[b.length()] <= 2 && Math.min(a.length(), b.length()) > 3;
    }
}
