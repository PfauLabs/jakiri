package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports tests that reach no production code: they check a copy of the logic kept in the test, a constant or nothing,
 * so they stay green whatever happens to the code they are named after.
 */
@UtilityClass
public final class TestWithoutSubjectRule {
    private static final int MAX_SHOWN_TESTS = 5;

    /** What a test uses to check something else; a call to any other library may be what the test is about. */
    private static final FqMatcher TOOLING = FqMatcher.compile(Set.of(
            "com.google.common.truth.*",
            "java.lang.*",
            "java.math.*",
            "java.time.*",
            "java.util.*",
            "lombok.*",
            "org.assertj.*",
            "org.hamcrest.*",
            "org.jspecify.*",
            "org.junit.*",
            "org.mockito.*",
            "org.slf4j.*",
            "org.testng.*"));

    /** Ways to reach files, classes or processes by name: the test may check a manifest, a schema or a binary. */
    private static final Set<String> INDIRECT = Set.of(
            "java.lang.Class",
            "java.lang.ClassLoader",
            "java.lang.Module",
            "java.lang.ModuleLayer",
            "java.lang.Process",
            "java.lang.ProcessBuilder",
            "java.lang.Runtime",
            "java.util.ResourceBundle",
            "java.util.Scanner",
            "java.util.ServiceLoader",
            "java.util.Timer");

    private static final List<String> INDIRECT_PACKAGES = List.of(
            "java.lang.foreign.",
            "java.lang.invoke.",
            "java.lang.reflect.",
            "java.util.concurrent.locks.",
            "java.util.jar.",
            "java.util.zip.");

    /** Annotations through which a runner, an extension or a container brings production code into the test. */
    private static final Set<String> WIRING_ANNOTATIONS = Set.of(
            "org.junit.runner.RunWith",
            "org.junit.jupiter.api.extension.ExtendWith",
            "org.junit.jupiter.api.extension.RegisterExtension",
            "org.junit.platform.suite.api.Suite");

    /** An extension that only creates mocks brings in nothing. */
    private static final Set<String> INERT_EXTENSIONS = Set.of("org.mockito.junit.jupiter.MockitoExtension");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var walker = new Walker(program);
        var testsByClass = new TreeMap<String, List<DeclFact>>();
        var detached = new TreeMap<String, List<DeclFact>>();
        var helpersByTest = new TreeMap<String, Set<String>>();
        var sharedHelpers = new TreeSet<String>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            var owner = d.ownerKey();
            if (owner == null
                    || !isTest(entry)
                    || !TestClasses.isRun(program, d)
                    || !hasProductionToTest(program, entry.unit())
                    || isTestOfTestCode(program, owner)) {
                continue;
            }
            testsByClass.computeIfAbsent(owner, k -> new ArrayList<>()).add(d);
            var walk = walker.walk(d);
            if (walk.reachesProduction()) {
                sharedHelpers.addAll(walk.helpers());
            } else if (!TestClasses.isInputOfAnotherTest(program, owner)) {
                detached.computeIfAbsent(owner, k -> new ArrayList<>()).add(d);
                helpersByTest.put(d.key(), walk.helpers());
            }
        }
        // A test of a helper that other tests rely on checks the tests themselves, which is a subject too.
        for (var tests : detached.values()) {
            tests.removeIf(
                    t -> helpersByTest.getOrDefault(t.key(), Set.of()).stream().anyMatch(sharedHelpers::contains));
        }
        detached.values().removeIf(List::isEmpty);

        var findings = new ArrayList<Finding.Item>();
        for (var e : detached.entrySet()) {
            e.getValue().sort(Comparator.comparing(DeclFact::pos));
            var total = testsByClass.getOrDefault(e.getKey(), List.of()).size();
            findings.add(finding(rule, e.getKey(), e.getValue(), total));
        }
        return findings;
    }

    private static boolean isTest(DeclEntry entry) {
        var d = entry.decl();
        return entry.unit().isTest()
                && !entry.unit().sourceSet().toLowerCase(Locale.ROOT).contains("fixture")
                && d.kind() == DeclKind.METHOD
                && !d.isGenerated()
                && !d.isAbstract()
                && isTestMethod(d)
                && !d.annotations().isEmpty();
    }

    private static boolean isTestMethod(DeclFact d) {
        return d.body() != null && d.body().isTestMethod();
    }

    /** {@code LaneSourceTest} checks {@code LaneSource}, which is a helper in the test tree. */
    private static boolean isTestOfTestCode(Program program, String classKey) {
        if (!classKey.endsWith("Test") && !classKey.endsWith("Tests")) {
            return false;
        }
        var subject = program.declsByKey.get(classKey.substring(0, classKey.lastIndexOf("Test")));
        return subject != null && subject.unit().isTest();
    }

    private static boolean hasProductionToTest(Program program, UnitFacts testUnit) {
        for (var u : program.facts.units()) {
            if (!u.isTest()
                    && !u.declarations().isEmpty()
                    && testUnit.dependencies().contains(u.unitId())) {
                return true;
            }
        }
        return false;
    }

    /** What a test runs: whether that includes production code, and the methods of test code among it. */
    private record Walk(boolean reachesProduction, Set<String> helpers) {}

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Walker {
        private final Program program;

        Walk walk(DeclFact test) {
            var helpers = new TreeSet<String>();
            var reachesProduction = false;
            var seen = new TreeSet<String>();
            var queue = new ArrayDeque<String>();
            enqueue(test.key(), seen, queue);
            while (!queue.isEmpty()) {
                var entry = program.declsByKey.get(queue.remove());
                if (entry == null) {
                    continue;
                }
                var d = entry.decl();
                if (!entry.unit().isTest()) {
                    reachesProduction = true;
                    continue;
                }
                reachesProduction |= mayReachOutside(d);
                if ((d.kind() == DeclKind.METHOD && !isTestMethod(d)) || isSharedMachinery(d)) {
                    helpers.add(d.key());
                }
                enqueue(d.ownerKey(), seen, queue);
                d.supertypes().forEach(s -> enqueue(s, seen, queue));
                for (var ref : program.refsFrom(d.key())) {
                    enqueue(ref.targetKey(), seen, queue);
                    enqueue(ref.targetOwnerFqName(), seen, queue);
                }
                for (var override : program.overridesBySuperKey.getOrDefault(d.key(), Set.of())) {
                    enqueue(override, seen, queue);
                }
                if (Program.isTypeDecl(d.kind())) {
                    enqueueMembersRunWithClass(d, test, seen, queue);
                } else if (isTestMethod(d)) {
                    enqueueNamedSources(d, seen, queue);
                }
            }
            return new Walk(reachesProduction, helpers);
        }

        /** A compiled pattern kept in a constant is a helper like a method is; a plain value is not. */
        private static boolean isSharedMachinery(DeclFact d) {
            return d.kind() == DeclKind.FIELD
                    && d.isStatic()
                    && d.isFinal()
                    && d.fieldType() != null
                    && d.fieldType().fqName().equals("java.util.regex.Pattern");
        }

        private void enqueue(@Nullable String key, Set<String> seen, ArrayDeque<String> queue) {
            if (key != null && program.declsByKey.containsKey(key) && seen.add(key)) {
                queue.add(key);
            }
        }

        /** A class runs its initializers and overrides, and JUnit its lifecycle methods, around every test. */
        private void enqueueMembersRunWithClass(
                DeclFact type, DeclFact test, Set<String> seen, ArrayDeque<String> queue) {
            for (var member : program.declsByOwner.getOrDefault(type.key(), List.of())) {
                var d = member.decl();
                var runs = switch (d.kind()) {
                    case METHOD ->
                        !isTestMethod(d) && (d.isOverride() || !d.annotations().isEmpty());
                    case CONSTRUCTOR, FIELD, ENUM_CONSTANT -> true;
                    default -> false;
                };
                if (runs && !d.key().equals(test.key())) {
                    enqueue(d.key(), seen, queue);
                }
            }
        }

        /** {@code @MethodSource("cases")}, or without a name the method of the same name. */
        private void enqueueNamedSources(DeclFact test, Set<String> seen, ArrayDeque<String> queue) {
            for (var annotation : test.annotations()) {
                if (!annotation.simpleName().endsWith("Source") || test.ownerKey() == null) {
                    continue;
                }
                for (var member : program.declsByOwner.getOrDefault(test.ownerKey(), List.of())) {
                    var name = member.decl().name();
                    if (annotation.stringArgs().contains(name) || name.equals(test.name())) {
                        enqueue(member.decl().key(), seen, queue);
                    }
                }
            }
        }

        /** Wired by a framework, or uses a library that is not a testing tool. */
        private boolean mayReachOutside(DeclFact d) {
            for (var annotation : d.annotations()) {
                if (program.declsByKey.containsKey(annotation.fqName())) {
                    if (!annotation.metaAnnotationFqNames().stream().allMatch(TestWithoutSubjectRule::isTooling)) {
                        return true;
                    }
                } else if (!isTooling(annotation.fqName())) {
                    return true;
                }
                if (isWiring(d, annotation.fqName(), annotation.metaAnnotationFqNames())) {
                    return true;
                }
            }
            for (var supertype : d.supertypes()) {
                if (!program.declsByKey.containsKey(supertype) && !isTooling(supertype)) {
                    return true;
                }
            }
            for (var ref : program.refsFrom(d.key())) {
                var owner = ref.targetOwnerFqName();
                if (!owner.isEmpty() && !program.declsByKey.containsKey(owner) && !isTooling(owner)) {
                    return true;
                }
            }
            return false;
        }

        private boolean isWiring(DeclFact d, String annotation, List<String> meta) {
            if (!WIRING_ANNOTATIONS.contains(annotation) && meta.stream().noneMatch(WIRING_ANNOTATIONS::contains)) {
                return false;
            }
            var literals = new TreeSet<String>();
            for (var ref : program.refsFrom(d.key())) {
                if (ref.kind() == RefKind.CLASS_LITERAL) {
                    literals.add(ref.targetKey());
                }
            }
            return literals.isEmpty() || !INERT_EXTENSIONS.containsAll(literals);
        }
    }

    private static boolean isTooling(String fqName) {
        return TOOLING.matches(fqName)
                && !INDIRECT.contains(fqName)
                && INDIRECT_PACKAGES.stream().noneMatch(fqName::startsWith);
    }

    private static Finding.Item finding(Rules.Rule rule, String owner, List<DeclFact> tests, int total) {
        var all = tests.size() == total;
        var shown = String.join(
                ", ",
                tests.stream()
                        .limit(MAX_SHOWN_TESTS)
                        .map(t -> "`" + t.name() + "` at " + t.pos().location())
                        .toList());
        var more = tests.size() > MAX_SHOWN_TESTS ? " and " + (tests.size() - MAX_SHOWN_TESTS) + " more" : "";
        return Finding.Item.builder()
                .rule(rule)
                .key(owner)
                .message((all ? "none of the " + total + " test(s)" : tests.size() + " of " + total + " tests")
                        + " in `" + Program.simpleName(owner) + "` " + (all ? "reaches" : "never reach")
                        + " production code")
                .pos(tests.getFirst().pos())
                .evidence(List.of(
                        "tests that cannot fail when production code breaks: " + shown + more,
                        "followed through test helpers, fields, supertypes and lifecycle methods; all they call is test"
                                + " code, the JDK and testing tools"))
                .fix("call the production code the test is named after instead of a copy of it, or delete the test")
                .legitIf("the test checks the JDK or a tool on purpose — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
