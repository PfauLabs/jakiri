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
import org.junit.jupiter.params.provider.CsvSource;

final class ConstantParameterRuleTest {
    private static final String RENDER = """
            package demo;
            final class Render {
                enum Mode { PLAIN, RICH }
                static String text(String s, boolean bold) { return bold ? "<b>" + s + "</b>" : s; }
                static String link(String s, String title) { return title != null ? s + title : s; }
                static String mode(String s, Mode mode) { return switch (mode) { case PLAIN -> s; case RICH -> s + s; }; }
                static int number(boolean bold) { return bold ? 1 : 0; }
                static String observed(@org.springframework.web.bind.annotation.RequestParam String s) { return s == null ? "" : s; }
                static String all(java.util.List<String> extra) { return extra.isEmpty() ? "" : extra.get(0); }
            }
            """;

    private static List<Finding.Item> check(Path dir, String mainBody, Map<String, String> tests, boolean library)
            throws IOException {
        var main = "package demo;\npublic final class Main { public static void main(String[] args) { " + mainBody
                + " } }\n";
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of(
                                "demo/Render.java",
                                RENDER,
                                "demo/Main.java",
                                main,
                                "org/springframework/web/bind/annotation/RequestParam.java",
                                "package org.springframework.web.bind.annotation;\npublic @interface RequestParam { }\n"),
                        tests,
                        library,
                        "constant-parameter")
                .findings();
    }

    @Test
    void reportsFlagThatNoCallTurnsOnAndNamesTheDeadBranch(@TempDir Path dir) throws IOException {
        var findings = check(dir, "Render.text(args[0], false); Render.text(args[1], false);", Map.of(), false);

        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("parameter `bold` of `demo.Render.text` is `false` at every call");
            assertThat(f.evidence().getFirst()).contains("2 production and 0 test call site(s)", "demo/Main.java:2:");
            assertThat(f.evidence().getLast()).contains("Render.java:4:57", "never runs");
        });
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Render.link(args[0], null);                    | title | null",
                "Render.mode(args[0], Render.Mode.PLAIN);       | mode  | Mode.PLAIN",
                "Render.all(java.util.List.of());               | extra | java.util.List.of()",
            })
    void reportsOtherConstantsThatSettleTheirBranch(String call, String param, String value, @TempDir Path dir)
            throws IOException {
        assertThat(check(dir, call, Map.of(), false))
                .singleElement()
                .satisfies(f -> assertThat(f.message())
                        .startsWith("parameter `" + param + "`")
                        .contains("`" + value + "`"));
    }

    @Test
    void followsParameterThatOnlyPassesAnotherConstantOn(@TempDir Path dir) throws IOException {
        var outer = "class Outer { static String text(String s, boolean bold) { return Render.text(s, bold); } }";

        assertThat(check(
                        dir,
                        "Outer.text(args[0], true); } } " + outer + " final class End { static {",
                        Map.of(),
                        false))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("demo.Render.text", "`true`"));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Render.text(args[0], false); Render.text(args[0], true);",
                "Render.text(args[0], args.length > 1);",
                "Render.link(args[0], \"x\");",
                "Render.number(false);",
                "Render.observed(null);",
                "Render.text(args[0], false); } static void unused(boolean b) { Render.text(\"\", b);",
                "java.util.function.BiFunction<String, Boolean, String> f = Render::text; Render.text(args[0], f == null);",
            })
    void staysSilentWhenCallsDifferOrAreNotConstant(String calls, @TempDir Path dir) throws IOException {
        assertThat(check(dir, calls, Map.of(), false)).isEmpty();
    }

    @Test
    void staysSilentWhenTestPassesTheOtherValue(@TempDir Path dir) throws IOException {
        var test = "package demo;\nclass RenderTest { void bold() { Render.text(\"a\", true); } }\n";

        assertThat(check(dir, "Render.text(args[0], false);", Map.of("demo/RenderTest.java", test), false))
                .isEmpty();
    }

    @Test
    void staysSilentOnReassignedParameterOverrideAndPublishedApi(@TempDir Path dir) throws IOException {
        var api = """
                package demo;
                public class Api {
                    public static int published(boolean fast) { return fast ? 1 : 2; }
                    static int reassigned(boolean fast) { fast = System.nanoTime() > 0; return fast ? 1 : 2; }
                    interface Shape { int area(boolean fast); }
                    static final class Square implements Shape {
                        @Override public int area(boolean fast) { return fast ? 1 : 2; }
                    }
                    public static int use() { return published(true) + reassigned(true) + new Square().area(true); }
                }
                """;

        assertThat(TestModels.analyzeSingleProject(
                                dir, Map.of("demo/Api.java", api), Map.of(), true, "constant-parameter")
                        .findings())
                .isEmpty();
    }

    @Test
    void staysSilentOnConstructorThatDeserializerCallsToo(@TempDir Path dir) throws IOException {
        var limits = """
                package demo;
                record Limits(String former) {
                    Limits(String former) { this.former = former != null ? former : ""; }
                    static <T> T read(String s, Class<T> type) { return null; }
                }
                """;
        var direct = "public final class Main { public static void main(String[] args) { new Limits(null);";
        var read = " Limits.read(args[0], Limits.class);";

        for (var isRead : new boolean[] {false, true}) {
            var main = "package demo;\n" + direct + (isRead ? read : "") + " } }\n";
            assertThat(TestModels.analyzeSingleProject(
                                    dir.resolve("read-" + isRead),
                                    Map.of("demo/Limits.java", limits, "demo/Main.java", main),
                                    Map.of(),
                                    false,
                                    "constant-parameter")
                            .findings())
                    .hasSize(isRead ? 0 : 1);
        }
    }
}
