package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports `@CacheEvict` with a key that no entry of the cache can have.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class MissedEvictionRule {
    private static final String PACKAGE = "org.springframework.cache.annotation.";
    private static final Pattern LETTER = Pattern.compile("[^\\d'.-]");
    private static final Pattern NUMBER = Pattern.compile("java\\.lang\\.(?:Byte|Integer|Long|Short)");
    private static final String PART = "#\\w+(?:\\??\\.\\w+(?:\\(\\))?)*|''";
    private static final Pattern VARIABLE = Pattern.compile("#(\\w+)((?:\\??\\.\\w+(?:\\(\\))?)*)");
    private static final Pattern LITERAL = Pattern.compile("'[^']*'");
    /// Parameters, their properties and texts, put together or in a list.
    private static final Pattern SIMPLE =
            Pattern.compile("\\{?\\s*(?:" + PART + ")(?:\\s*[+,]\\s*(?:" + PART + "))*\\s*}?");
    private static final Map<String, String> BOXED = Map.of(
            "boolean", "java.lang.Boolean",
            "char", "java.lang.Character",
            "double", "java.lang.Double",
            "float", "java.lang.Float",
            "int", "java.lang.Integer",
            "long", "java.lang.Long");
    /// What is not known of a key: the value of a property.
    private static final String ANYTHING = "?";

    private final Program program;
    private final Rules.Rule rule;
    private final Map<String, List<Entry>> cached = new TreeMap<>();
    private final List<Entry> evicted = new ArrayList<>();

    /// The key that a method uses for a cache.
    ///
    /// @param shape the key with the types of its parts: `{long, int}`, `long + '_' + long`
    private record Entry(DeclFact method, String cache, String shape, String shown) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var rules = new MissedEvictionRule(program, rule);
        rules.collect();
        var findings = new ArrayList<Finding.Item>();
        for (var entry : rules.evicted) {
            var there = rules.cached.getOrDefault(entry.cache(), List.of());
            if (!there.isEmpty() && there.stream().noneMatch(c -> fits(c.shape(), entry.shape()))) {
                findings.add(rules.missed(entry, there.get(0)));
            }
        }
        return findings;
    }

    private void collect() {
        var byHand = CacheNames.inCode(program.flow());
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() != DeclKind.METHOD) {
                continue;
            }
            for (var annotation : method.annotations()) {
                var kind = annotation.fqName().startsWith(PACKAGE) ? annotation.simpleName() : "";
                if (!Set.of("Cacheable", "CacheEvict", "CachePut").contains(kind)
                        || annotation.attrStrings().containsKey("keyGenerator")
                        || annotation.settings().stream()
                                .anyMatch(s -> s.replace(" ", "").equals("allEntries=true"))) {
                    continue;
                }
                var key = String.join("", annotation.attrStrings().getOrDefault("key", List.of()));
                // `key = Keys.ALL`
                var isInConstant = key.isEmpty()
                        && annotation.settings().stream()
                                .anyMatch(t -> t.strip().startsWith("key"));
                var shape = isInConstant ? ANYTHING : key.isEmpty() ? defaultShape(method) : shape(method, key);
                var shown = key.isEmpty() ? "all parameters" : key;
                for (var cache : caches(method, annotation)) {
                    if (!byHand.contains(cache)) {
                        var found = new Entry(method, cache, shape, shown);
                        if (kind.equals("CacheEvict")) {
                            evicted.add(found);
                        } else {
                            cached.computeIfAbsent(cache, k -> new ArrayList<>())
                                    .add(found);
                        }
                    }
                }
            }
        }
    }

    private List<String> caches(DeclFact method, AnnotationFact annotation) {
        var own = CacheNames.in(annotation).toList();
        var owner = method.ownerKey() == null ? null : program.declsByKey.get(method.ownerKey());
        if (!own.isEmpty() || owner == null) {
            return own;
        }
        return owner.decl().annotations().stream()
                .filter(a -> a.fqName().equals(PACKAGE + "CacheConfig"))
                .flatMap(a -> CacheNames.in(a))
                .toList();
    }

    /// Without a key, Spring takes a single parameter as it is, and puts several into a `SimpleKey`.
    private String defaultShape(DeclFact method) {
        var types = method.params().stream().map(p -> type(p.type().fqName())).toList();
        return types.size() == 1 ? types.get(0) : "SimpleKey(" + String.join(",", types) + ")";
    }

    private String shape(DeclFact method, String key) {
        var plain = LITERAL.matcher(key).replaceAll("''");
        // The result of a call, an index or the like may be anything.
        if (!SIMPLE.matcher(plain).matches()) {
            return ANYTHING;
        }
        return VARIABLE.matcher(key)
                .replaceAll(m -> Matcher.quoteReplacement(method.params().stream()
                        .filter(p -> m.group(2).isEmpty()
                                && (p.name().equals(m.group(1)) || m.group(1).matches("[ap]" + p.index())))
                        .map(p -> type(p.type().fqName()))
                        .findFirst()
                        .orElse(ANYTHING)))
                .replaceAll("\\s+", "");
    }

    /// The name of a type if no other type has objects that are equal to its own, or [#ANYTHING].
    private String type(String name) {
        var boxed = BOXED.getOrDefault(name, name);
        if (boxed.startsWith("java.lang.")
                && !boxed.equals("java.lang.Object")
                && !boxed.equals("java.lang.CharSequence")) {
            return boxed;
        }
        var entry = program.declsByKey.get(name);
        return entry != null && entry.decl().kind() != DeclKind.INTERFACE ? name : ANYTHING;
    }

    private static boolean fits(String shape, String other) {
        if (shape.equals(other) || shape.equals(ANYTHING) || other.equals(ANYTHING)) {
            return true;
        }
        var parts = parts(shape);
        var others = parts(other);
        // A cache such as Redis turns keys into text, where a list of one is the same as its element.
        if (parts.size() != others.size() || (parts.size() > 1 && isList(shape) != isList(other))) {
            return false;
        }
        return IntStream.range(0, parts.size()).allMatch(i -> isSame(parts.get(i), others.get(i)));
    }

    /// Whether two parts of keys can be equal. A number is, in Redis, equal to the text for it.
    private static boolean isSame(String part, String other) {
        if (part.equals(other) || part.equals(ANYTHING) || other.equals(ANYTHING)) {
            return true;
        }
        if (!isSimple(part) || !isSimple(other) || isNoNumber(part, other) || isNoNumber(other, part)) {
            return false;
        }
        var start = start(part);
        var otherStart = start(other);
        return (LITERAL.matcher(part).matches() && LITERAL.matcher(other).matches())
                ? start.equals(otherStart)
                : start.startsWith(otherStart) || otherStart.startsWith(start);
    }

    /// Whether a text such as `'user:' + #id` meets a number, which has no such letters.
    private static boolean isNoNumber(String text, String number) {
        return NUMBER.matcher(number).matches()
                && LITERAL.matcher(text)
                        .results()
                        .anyMatch(m -> LETTER.matcher(m.group()).find());
    }

    /// The text that a key starts with, as far as it is written out.
    private static String start(String part) {
        var literal = LITERAL.matcher(part);
        return literal.lookingAt() ? literal.group().replace("'", "") : "";
    }

    private static boolean isSimple(String part) {
        return part.startsWith("java.lang.") || part.contains("'") || part.contains("+");
    }

    private static boolean isList(String shape) {
        return shape.startsWith("{") || shape.startsWith("SimpleKey(");
    }

    private static List<String> parts(String shape) {
        if (!isList(shape)) {
            return List.of(shape);
        }
        return List.of(shape.replaceAll("^\\{|}$|^SimpleKey\\(|\\)$", "").split(",", -1));
    }

    private Finding.Item missed(Entry evict, Entry cached) {
        var name = "`" + evict.cache() + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(evict.method().key() + "#" + evict.cache())
                .message("this never removes anything from " + name + ", so users keep seeing the old data")
                .pos(evict.method().pos())
                .evidence(List.of(
                        "it removes the entry with the key `" + evict.shown() + "`",
                        "`" + cached.method().name() + "` keeps its results under `" + cached.shown() + "` ("
                                + cached.method().pos().location() + "), and no such key is ever equal"))
                .fix("use the same key in both places, or `allEntries = true`")
                .legitIf("another program fills the cache — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
