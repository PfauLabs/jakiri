package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class SkippedTestRuleTest {
    private static final String SUREFIRE = "**/Test*.java,**/*Test.java,**/*Tests.java,**/*TestCase.java|**/*$*";

    private static List<Finding.Item> check(Path dir, String className, String body, List<String> selections)
            throws IOException {
        var src = TestModels.writeSources(
                dir.resolve("src/test/java"),
                Map.of(
                        "org/junit/jupiter/api/Test.java",
                        "package org.junit.jupiter.api;\npublic @interface Test { }\n",
                        "org/junit/jupiter/api/Nested.java",
                        "package org.junit.jupiter.api;\npublic @interface Nested { }\n",
                        "org/junit/jupiter/api/Disabled.java",
                        "package org.junit.jupiter.api;\npublic @interface Disabled { }\n",
                        "demo/" + className + ".java",
                        "package demo;\nimport org.junit.jupiter.api.*;\nclass " + className + " {\n" + body
                                + "\n}\n"));
        var unit = TestModels.unitBuilder(":", "test")
                .isTest(true)
                .javaDirs(List.of(src))
                .testSelections(selections)
                .build();
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, Set.of("skipped-test"), null, Map.of(), Set.of())
                .report()
                .findings();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "@Test private void parses() { }                | it is private",
                "@Test static void parses() { }                 | it is static",
                "@Test String parses() { return \"\"; }         | it returns `String`",
            })
    void reportsMethodThatJupiterPassesOver(String method, String why, @TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseTest", method, List.of()))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).isEqualTo("JUnit never runs `ParseTest.parses`: " + why));
    }

    @Test
    void reportsInnerClassWithoutNested(@TempDir Path dir) throws IOException {
        var body = "class Empty { @Test void a() { } @Test void b() { } } @Nested class Full { @Test void c() { } }";

        assertThat(check(dir, "ParseTest", body, List.of()))
                .singleElement()
                .satisfies(f -> assertThat(f.message())
                        .isEqualTo("JUnit never runs the 2 test(s) in `Empty`: an inner class needs `@Nested`"));
    }

    @Test
    void reportsClassNameThatNoMavenPluginSelects(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseIT", "@Test void parses() { }", List.of(SUREFIRE)))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.message())
                            .isEqualTo(
                                    "Maven never runs the 1 test(s) in `ParseIT`: no test plugin selects a class of that name");
                    assertThat(f.evidence().getFirst()).contains("**/*Test.java", "except **/*$*");
                });
    }

    @Test
    void reportsStaticNestedClassThatSurefireLeavesOut(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseTest", "static class Empty { @Test void a() { } }", List.of(SUREFIRE)))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).endsWith("`Empty`: it is a static nested class"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "**/*IT.java|**/*$*",
                "ParseIT|",
                "demo/Parse*.java|**/*$*",
                "demo.ParseIT|",
                "**/*|**/*$*",
            })
    void staysSilentWhenAnyExecutionSelectsTheClass(String selection, @TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseIT", "@Test void parses() { }", List.of(SUREFIRE, selection)))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "@Disabled @Test void parses() { }",
                "@Test void parses() { } public static void main(String[] args) { }",
                "private void helper() { }",
                "static class Broken { @Test private void a() { } } void use() { System.out.println(Broken.class); }",
            })
    void staysSilentOnDisabledManualAndFixtureTests(String body, @TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseProbeIT", body, List.of())).isEmpty();
        assertThat(check(dir.resolve("maven"), "ParseRunner", body, List.of(SUREFIRE)))
                .filteredOn(f -> !f.message().contains("Broken"))
                .isEmpty();
    }

    @Test
    void staysSilentOnNamesWhenTheBuildDoesNotTellWhatItSelects(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "ParseIT", "@Test void parses() { }", List.of())).isEmpty();
    }

    @Test
    void staysSilentOnTestThatWaitsForAnEnvironment(@TempDir Path dir) throws IOException {
        var nested = "@interface EnabledIfServer { } @EnabledIfServer static class Live { @Test void answers() { } }";

        assertThat(check(dir, "ParseTest", nested, List.of(SUREFIRE))).isEmpty();
    }
}
