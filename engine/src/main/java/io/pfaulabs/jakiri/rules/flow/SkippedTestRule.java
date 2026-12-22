package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports tests that never run while the build stays green: JUnit Jupiter passes over a private, static or non-void
 * {@code @Test} method and an inner class without {@code @Nested}, and Surefire and Failsafe over a class whose name none
 * of their executions selects.
 */
@UtilityClass
public final class SkippedTestRule {
    private static final String JUPITER = "org.junit.jupiter.";
    private static final Set<String> JUPITER_TESTS = Set.of(
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.params.ParameterizedTest");
    private static final Set<String> TESTS = Set.of(
            "org.junit.Test",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.jupiter.params.ParameterizedTest");
    private static final Pattern MANUAL = Pattern.compile("Benchmark|Perf|Manual|Demo|Probe|Example|Sample");
    private static final Set<String> SELECTING_ANNOTATIONS =
            Set.of("IncludeClassNamePatterns", "SelectPackages", "SelectClasses", "Suite", "SuiteClasses");

    private static final Map<String, Pattern> GLOBS = new ConcurrentHashMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        for (var unit : program.facts.units()) {
            if (!unit.isTest()) {
                continue;
            }
            var selectsItself = unit.declarations().stream()
                    .flatMap(d -> d.annotations().stream())
                    .anyMatch(a -> SELECTING_ANNOTATIONS.contains(a.simpleName()));
            for (var d : unit.declarations()) {
                var entry = program.declsByKey.get(d.key());
                if (entry == null || !entry.unit().unitId().equals(unit.unitId()) || d.isGenerated()) {
                    continue;
                }
                if (d.kind() == DeclKind.METHOD) {
                    addUnlessNull(findings, checkMethod(program, rule, d));
                } else if (d.kind() == DeclKind.CLASS && !selectsItself) {
                    addUnlessNull(findings, checkClass(program, rule, entry));
                }
            }
        }
        return findings;
    }

    private static void addUnlessNull(List<Finding.Item> findings, Finding.@Nullable Item finding) {
        if (finding != null) {
            findings.add(finding);
        }
    }

    private static Finding.@Nullable Item checkMethod(Program program, Rules.Rule rule, DeclFact test) {
        if (!hasAnnotation(test, JUPITER_TESTS)
                || !TestClasses.isRun(program, test)
                || isInputOfAnotherTest(program, test)) {
            return null;
        }
        String why;
        if (test.visibility() == Visibility.PRIVATE) {
            why = "it is private";
        } else if (test.isStatic()) {
            why = "it is static";
        } else if (test.returnType() != null && !test.returnType().fqName().equals("void")) {
            why = "it returns `" + Program.simpleName(test.returnType().fqName()) + "`";
        } else {
            return null;
        }
        return item(
                rule,
                test,
                "JUnit never runs `" + nameWithClass(test) + "`: " + why,
                "JUnit Jupiter passes over private, static and non-void `@Test` methods; before 5.13 it says nothing, since"
                        + " then it logs a warning and the build stays green",
                "make it a non-private instance method that returns `void`, or drop `@Test` if it is a helper");
    }

    private static Finding.@Nullable Item checkClass(Program program, Rules.Rule rule, DeclEntry entry) {
        var type = entry.decl();
        var tests = testsOf(program, type);
        if (tests == 0
                || type.isAbstract()
                || program.implementorsBySuperFq.containsKey(type.fqName())
                || MANUAL.matcher(type.name()).find()
                || isInputOfAnotherTest(program, type)
                || hasMain(program, type)) {
            return null;
        }
        var count = tests + " test(s)";
        var owner = type.ownerKey() == null ? null : program.declsByKey.get(type.ownerKey());
        if (owner != null && !type.isStatic() && owner.decl().kind() == DeclKind.CLASS) {
            return hasAnnotation(type, Set.of("org.junit.jupiter.api.Nested")) || !usesJupiter(program, type)
                    ? null
                    : item(
                            rule,
                            type,
                            "JUnit never runs the " + count + " in `" + type.name()
                                    + "`: an inner class needs `@Nested`",
                            "JUnit Jupiter passes over an inner class without `@Nested`; before 5.13 it says nothing, since"
                                    + " then it logs a warning and the build stays green",
                            "annotate `" + type.name() + "` with `@Nested`");
        }
        if (entry.unit().testSelections().isEmpty()
                || hasAnnotationNamed(type, "RunWith")
                || type.annotations().stream().anyMatch(a -> a.simpleName().startsWith("EnabledIf"))
                || (owner != null && hasAnnotationNamed(owner.decl(), "RunWith"))
                || isSelected(entry.unit(), type)) {
            return null;
        }
        var isNested = owner != null;
        return item(
                rule,
                type,
                "Maven never runs the " + count + " in `" + type.name() + "`: "
                        + (isNested ? "it is a static nested class" : "no test plugin selects a class of that name"),
                "Surefire and Failsafe select in this module: "
                        + String.join("; ", entry.unit().testSelections()).replace("|", " except "),
                isNested
                        ? "make it an inner class with `@Nested`, or move it to a file of its own"
                        : "rename the class, add its name to `<includes>`, or bind the Failsafe plugin if it is an"
                                + " integration test");
    }

    private static int testsOf(Program program, DeclFact type) {
        var tests = 0;
        for (var member : program.declsByOwner.getOrDefault(type.key(), List.of())) {
            var d = member.decl();
            if (d.kind() == DeclKind.METHOD && hasAnnotation(d, TESTS) && TestClasses.isRun(program, d)) {
                tests++;
            }
        }
        return tests;
    }

    private static boolean usesJupiter(Program program, DeclFact type) {
        return program.declsByOwner.getOrDefault(type.key(), List.of()).stream()
                .flatMap(m -> m.decl().annotations().stream())
                .anyMatch(a -> a.fqName().startsWith(JUPITER));
    }

    private static boolean hasMain(Program program, DeclFact type) {
        return program.declsByOwner.getOrDefault(type.key(), List.of()).stream()
                .anyMatch(m -> m.decl().body() != null && m.decl().body().isMainMethod());
    }

    /** The class, or one around it, is handed to a runner by another test. */
    private static boolean isInputOfAnotherTest(Program program, DeclFact d) {
        for (var key = Program.isTypeDecl(d.kind()) ? d.key() : d.ownerKey(); key != null; ) {
            if (TestClasses.isInputOfAnotherTest(program, key)) {
                return true;
            }
            var entry = program.declsByKey.get(key);
            key = entry == null ? null : entry.decl().ownerKey();
        }
        return false;
    }

    private static boolean isSelected(UnitFacts unit, DeclFact type) {
        var pkg = type.packageName();
        var nested = pkg.isEmpty() ? type.fqName() : type.fqName().substring(pkg.length() + 1);
        var path = (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + nested.replace('.', '$');
        for (var selection : unit.testSelections()) {
            var parts = selection.split("\\|", -1);
            if (matchesAny(parts[0], path) && !matchesAny(parts[1], path)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAny(String globs, String path) {
        for (var glob : globs.split(",", -1)) {
            if (!glob.isEmpty()
                    && GLOBS.computeIfAbsent(glob, SkippedTestRule::compile)
                            .matcher(path)
                            .matches()) {
                return true;
            }
        }
        return false;
    }

    /** {@code **} spans directories, {@code *} stays in one; a pattern without a directory matches in any. */
    private static Pattern compile(String glob) {
        var bare = glob.replaceFirst("\\.(java|class)$", "");
        if (bare.indexOf('/') < 0) {
            bare = bare.indexOf('.') >= 0 ? bare.replace('.', '/') : "**/" + bare;
        }
        var regex = new StringBuilder();
        for (var i = 0; i < bare.length(); i++) {
            if (bare.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 2;
            } else if (bare.startsWith("**", i)) {
                regex.append(".*");
                i++;
            } else if (bare.charAt(i) == '*') {
                regex.append("[^/]*");
            } else {
                regex.append(Pattern.quote(String.valueOf(bare.charAt(i))));
            }
        }
        return Pattern.compile(regex.toString());
    }

    private static boolean hasAnnotation(DeclFact d, Set<String> names) {
        return d.annotations().stream()
                .anyMatch(a -> names.contains(a.fqName())
                        || a.metaAnnotationFqNames().stream().anyMatch(names::contains));
    }

    private static boolean hasAnnotationNamed(DeclFact d, String simpleName) {
        return d.annotations().stream().anyMatch(a -> a.simpleName().equals(simpleName));
    }

    private static String nameWithClass(DeclFact method) {
        return (method.ownerFqName() == null ? "" : Program.simpleName(method.ownerFqName()) + ".") + method.name();
    }

    private static Finding.Item item(Rules.Rule rule, DeclFact d, String message, String evidence, String fix) {
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message(message)
                .pos(d.pos())
                .evidence(List.of(evidence))
                .fix(fix)
                .legitIf("another build, profile or engine runs it — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
