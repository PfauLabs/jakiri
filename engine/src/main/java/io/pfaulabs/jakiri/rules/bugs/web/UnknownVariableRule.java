package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports names in the annotations of a method that none of its parameters has.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnknownVariableRule {
    private static final Pattern VARIABLE = Pattern.compile("#(\\w+)");
    private static final Pattern QUOTED = Pattern.compile("'[^']*'");
    private static final Pattern IN_PATH = Pattern.compile("\\{\\*?([^/{}:]+)(?::(?:[^{}]|\\{[^{}]*})*)?}");
    private static final Pattern POSITION = Pattern.compile("[ap]\\d+");
    private static final Set<String> KNOWN = Set.of(
            "root", "result", "returnObject", "filterObject", "this", "authentication", "principal", "event", "oauth2");
    private static final Set<String> EVALUATED =
            Set.of("Cacheable", "CacheEvict", "CachePut", "PostAuthorize", "PostFilter", "PreAuthorize", "PreFilter");
    private static final Pattern TEXT = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
    /// A path that is not only written out: `value = Api.USERS`, `PREFIX + "/{id}"`.
    private static final Pattern PATH_IN_CONSTANT = Pattern.compile("(?:(?:value|path)\\s*=)?[^=]*\\w[^=]*");

    private static final String PATH_VARIABLE = "org.springframework.web.bind.annotation.PathVariable";

    private final Program program;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnknownVariableRule(program, rule);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() != DeclKind.METHOD) {
                continue;
            }
            for (var annotation : method.annotations()) {
                var unknown = annotation.fqName().startsWith("org.springframework.")
                                && EVALUATED.contains(annotation.simpleName())
                        ? unknownIn(method, annotation)
                        : null;
                if (unknown != null) {
                    findings.add(check.finding(
                            method,
                            unknown,
                            "`#" + unknown + "` in `@" + annotation.simpleName()
                                    + "` never has a value, since no parameter has this name",
                            "an unknown name in an expression is `null`, and Spring says nothing about it",
                            "write the name of a parameter: " + names(method)));
                }
            }
            check.checkPath(method, findings);
        }
        return findings;
    }

    private static @Nullable String unknownIn(DeclFact method, AnnotationFact annotation) {
        // In `@PreAuthorize` the value is an expression, in `@Cacheable` it is the name of a cache.
        var attributes =
                annotation.simpleName().startsWith("Cach") ? List.of("condition", "key", "unless") : List.of("value");
        var expressions = attributes.stream()
                .flatMap(n -> annotation.attrStrings().getOrDefault(n, List.of()).stream())
                .toList();
        for (var text : expressions) {
            var names = VARIABLE.matcher(QUOTED.matcher(text).replaceAll("''"));
            while (names.find()) {
                var name = names.group(1);
                if (!KNOWN.contains(name)
                        && !POSITION.matcher(name).matches()
                        && method.params().stream()
                                .noneMatch(p -> p.name().equals(name)
                                        || p.annotations().stream()
                                                .anyMatch(a -> a.stringArgs().contains(name)))) {
                    return name;
                }
            }
        }
        return null;
    }

    private static String names(DeclFact method) {
        return method.params().isEmpty()
                ? "there is none"
                : String.join(
                        ", ",
                        method.params().stream().map(p -> "`" + p.name() + "`").toList());
    }

    private void checkPath(DeclFact method, List<Finding.Item> findings) {
        var paths = paths(method);
        var owner = method.ownerKey() == null ? null : program.declsByKey.get(method.ownerKey());
        // A path in a constant that is not known here, or in a superclass, may have any name in it.
        if (paths.isEmpty()
                || owner == null
                || hasUnknownPath(method)
                || hasUnknownPath(owner.decl())
                || owner.decl().supertypes().stream().anyMatch(program.declsByKey::containsKey)) {
            return;
        }
        paths.addAll(paths(owner.decl()));
        var known = new TreeSet<String>();
        for (var path : paths) {
            var names = IN_PATH.matcher(path);
            while (names.find()) {
                known.add(names.group(1));
            }
        }
        for (var parameter : method.params()) {
            var name = nameInPath(parameter);
            if (name != null && !known.contains(name)) {
                findings.add(finding(
                        method,
                        name,
                        "the path has no `{" + name + "}`, so each request to `" + method.name() + "` fails",
                        "the path is `" + String.join("`, `", paths)
                                + "`, and Spring answers with `MissingPathVariableException`",
                        known.isEmpty()
                                ? "add `{" + name + "}` to the path"
                                : "use the name in the path: `" + String.join("`, `", known) + "`"));
            }
        }
    }

    /// The name that the parameter has to have in the path, or null if it may be missing there or is not known.
    private static @Nullable String nameInPath(ParamFact parameter) {
        if (parameter.type().isOptional() || parameter.type().fqName().equals("java.util.Map")) {
            return null;
        }
        for (var annotation : parameter.annotations()) {
            // The settings have `required = false`, and names in constants.
            if (annotation.fqName().equals(PATH_VARIABLE)
                    && annotation.settings().isEmpty()) {
                return annotation.stringArgs().isEmpty()
                        ? parameter.name()
                        : annotation.stringArgs().get(0);
            }
        }
        return null;
    }

    private static boolean hasUnknownPath(DeclFact declaration) {
        return mappings(declaration)
                .flatMap(a -> a.settings().stream())
                .anyMatch(s ->
                        PATH_IN_CONSTANT.matcher(TEXT.matcher(s).replaceAll("")).matches());
    }

    private static Stream<AnnotationFact> mappings(DeclFact declaration) {
        return declaration.annotations().stream()
                .filter(a -> a.fqName().startsWith("org.springframework.web.bind.annotation.")
                        && a.simpleName().endsWith("Mapping"));
    }

    private static List<String> paths(DeclFact declaration) {
        var result = new ArrayList<String>();
        mappings(declaration).forEach(a -> {
            result.addAll(a.attrStrings().getOrDefault("value", List.of()));
            result.addAll(a.attrStrings().getOrDefault("path", List.of()));
        });
        return result;
    }

    private Finding.Item finding(DeclFact method, String name, String message, String evidence, String fix) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + name)
                .message(message)
                .pos(method.pos())
                .evidence(List.of(evidence))
                .fix(fix)
                .legitIf("something else sets the name — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
