package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class TestWithoutSubjectRuleTest {
    private static final String PREFIX = """
            package demo;
            public final class Prefix {
                static String of(String a, String b) { return a.startsWith(b) ? b : ""; }
                public static void main(String[] args) { of(args[0], args[1]); }
            }
            """;

    private static List<Finding.Item> check(Path dir, String testClassBody) throws IOException {
        var junit = "package org.junit.jupiter.api;\npublic @interface Test { }\n";
        var test = "package demo;\nimport org.junit.jupiter.api.Test;\nclass PrefixTest {\n" + testClassBody + "\n}\n";
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/Prefix.java", PREFIX),
                        Map.of("org/junit/jupiter/api/Test.java", junit, "demo/PrefixTest.java", test),
                        false,
                        "test-without-subject")
                .findings();
    }

    @Test
    void reportsTestsOfPrivateCopyOncePerClass(@TempDir Path dir) throws IOException {
        var body = """
                private static String prefix(String a, String b) { return a.startsWith(b) ? b : ""; }
                @Test void findsPrefix() { assert prefix("ab", "a").equals("a"); }
                @Test void noPrefix() { assert prefix("ab", "c").isEmpty(); }
                """;

        assertThat(check(dir, body)).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("none of the 2 test(s) in `PrefixTest` reaches production code");
            assertThat(f.evidence().getFirst()).contains("`findsPrefix` at", "`noPrefix` at");
        });
    }

    @Test
    void namesOnlyTheDetachedTests(@TempDir Path dir) throws IOException {
        var body = """
                @Test void real() { Prefix.of("ab", "a"); }
                @Test void constant() { assert 1 + 1 == 2; }
                """;

        assertThat(check(dir, body))
                .singleElement()
                .satisfies(f ->
                        assertThat(f.message()).isEqualTo("1 of 2 tests in `PrefixTest` never reach production code"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "private String run() { return Prefix.of(\"ab\", \"a\"); } @Test void viaHelper() { run(); }",
                "private final String p = Prefix.of(\"ab\", \"a\"); @Test void viaField() { assert p != null; }",
                "@Test void viaReflection() throws Exception { Class.forName(\"demo.Prefix\"); }",
                "@Test void viaFile() throws Exception { java.nio.file.Files.readString(java.nio.file.Path.of(\"pom.xml\")); }",
                "@Disabled @Test void off() { } @interface Disabled { }",
                "@Before void init() { Prefix.of(\"a\", \"b\"); } @interface Before { } @Test void viaLifecycle() { }",
            })
    void staysSilentWhenProductionIsReachedInAnyWay(String body, @TempDir Path dir) throws IOException {
        assertThat(check(dir, body)).isEmpty();
    }

    @Test
    void staysSilentOnTestOfHelperThatOtherTestsRelyOn(@TempDir Path dir) throws IOException {
        var body = """
                private static String norm(String s) { return s.trim(); }
                @Test void real() { assert norm(Prefix.of("ab", "a")).equals("a"); }
                @Test void normTrims() { assert norm(" a ").equals("a"); }
                """;

        assertThat(check(dir, body)).isEmpty();
    }

    @Test
    void staysSilentOnTestClassThatIsInputOfAnotherTest(@TempDir Path dir) throws IOException {
        var body = """
                static class Sample { @Test void sample() { } }
                @Test void runs() { Prefix.of(Sample.class.getName(), "a"); }
                """;

        assertThat(check(dir, body)).isEmpty();
    }
}
