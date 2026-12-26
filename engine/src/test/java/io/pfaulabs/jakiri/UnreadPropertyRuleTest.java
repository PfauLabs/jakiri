package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class UnreadPropertyRuleTest {
    private static List<Finding.Item> check(Path dir, String mainBody) throws IOException {
        var main = """
                package demo;
                import java.util.*;
                public final class Main {
                    record Report(int files, List<String> skipped) { }
                    static Report build(int n) { return new Report(n, List.of("a")); }
                    static void log(Object o) { System.out.println(o); }
                    public static void main(String[] args) { Report r = build(args.length); int f = r.files(); %s }
                }
                """.formatted(mainBody);
        return TestModels.analyzeSingleProject(dir, Map.of("demo/Main.java", main), Map.of(), false, "unread-property")
                .findings();
    }

    @Test
    void reportsRecordComponentThatIsComputedAndLost(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "")).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("production code fills in `Report.skipped` but never reads it");
            assertThat(f.evidence().getFirst()).contains("Main.java:5:");
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "r.skipped();",
                "if (r instanceof Report(int n, var skipped)) { log(skipped); }",
                "log(r);",
                "log(List.of(r));",
                "String s = \"report \" + r;",
                "r.equals(build(2));",
                "Set<Report> seen = new HashSet<>(); seen.add(r);",
                "Map<Report, String> names = new TreeMap<>();",
                "java.util.stream.Stream.of(1).collect(java.util.stream.Collectors.toMap(n -> build(n), n -> n));",
                "Object o = r;",
                "Object o; o = r;",
                "Object o = f > 1 ? r : List.of();",
                "log(f > 1 ? r : \"none\");",
                "Map<String, Object> model = new HashMap<>(); model.put(\"report\", r);",
                "Comparator<Report> c = Comparator.comparing(x -> x.skipped().size());",
            })
    void staysSilentWhenTheValueIsReadOrUsedAsAWhole(String use, @TempDir Path dir) throws IOException {
        assertThat(check(dir, use)).isEmpty();
    }

    @Test
    void plainContainersDoNotLookIntoTheValue(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "List<Report> all = new ArrayList<>(); all.add(r); Optional<Report> o = Optional.of(r);"))
                .hasSize(1);
    }

    @Test
    void reportsLombokFieldWithoutCallerOfItsGeneratedGetter(@TempDir Path dir) throws IOException {
        var job = """
                package demo;
                @lombok.Getter @lombok.AllArgsConstructor
                class Job { private final String name; private final long startedAt; }
                """;
        var main = """
                package demo;
                public final class Main {
                    public static void main(String[] args) { new Job(args[0], 1L).getName(); }
                }
                """;
        var jars = List.of(TestModels.lombokJar());

        assertThat(TestModels.analyzeSingleProject(
                                dir,
                                Map.of("demo/Job.java", job, "demo/Main.java", main),
                                Map.of(),
                                false,
                                jars,
                                jars,
                                21,
                                Set.of("unread-property"))
                        .findings())
                .extracting(Finding.Item::message)
                .containsExactly("production code fills in `Job.startedAt` but never reads it");
    }

    @Test
    void staysSilentOnGeneratedBuilderThatNobodyAsksFor(@TempDir Path dir) throws IOException {
        var job = "package demo;\n@lombok.Data @lombok.Builder\nclass Job { private String name; }\n";
        var main =
                "package demo;\npublic final class Main { static Job job; public static void main(String[] a) { } }\n";
        var jars = List.of(TestModels.lombokJar());

        assertThat(TestModels.analyzeSingleProject(
                                dir,
                                Map.of("demo/Job.java", job, "demo/Main.java", main),
                                Map.of(),
                                false,
                                jars,
                                jars,
                                21,
                                Set.of("unread-property"))
                        .findings())
                .isEmpty();
    }

    @Test
    void exceptionIsPrintedWithItsToStringWhereverItIsLogged(@TempDir Path dir) throws IOException {
        var main = """
                package demo;
                public final class Main {
                    @lombok.Getter static class Plain extends RuntimeException {
                        private final String silent; Plain(String s) { silent = s; } }
                    @lombok.Getter @lombok.ToString static class Printed extends RuntimeException {
                        private final String shown; Printed(String s) { shown = s; } }
                    @lombok.Getter static class NeverThrown extends RuntimeException {
                        private final String lost; NeverThrown(String s) { lost = s; } }
                    static boolean is(Exception e) { return e instanceof NeverThrown; }
                    public static void main(String[] args) {
                        if (is(null)) throw new Plain(args[0]);
                        throw new Printed(args[0]);
                    }
                }
                """;

        var jars = List.of(TestModels.lombokJar());

        assertThat(TestModels.analyzeSingleProject(
                                dir,
                                Map.of("demo/Main.java", main),
                                Map.of(),
                                false,
                                jars,
                                jars,
                                21,
                                Set.of("unread-property"))
                        .findings())
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("`Plain.silent`"));
    }

    @Test
    void annotatedElementOfSerializedRecordIsSerializedToo(@TempDir Path dir) throws IOException {
        var sources = Map.of(
                "demo/Valid.java",
                "package demo;\nimport java.lang.annotation.*;\n@Target(ElementType.TYPE_USE) @interface Valid { }\n",
                "demo/Main.java",
                """
                package demo;
                import java.util.List;
                public final class Main {
                    record Host(String name) { }
                    record Scan(List<@Valid Host> hosts) { }
                    static void send(Object body) { System.out.println(body); }
                    public static void main(String[] args) { send(new Scan(List.of(new Host(args[0])))); }
                }
                """);

        assertThat(TestModels.analyzeSingleProject(dir, sources, Map.of(), false, "unread-property")
                        .findings())
                .isEmpty();
    }

    /// `List<?>` says nothing about what is in the list, so the handler itself has to.
    @Test
    void whatAHandlerReturnsBehindAWildcardIsSerialized(@TempDir Path dir) throws IOException {
        var sources = Map.of(
                "org/springframework/web/bind/annotation/GetMapping.java",
                "package org.springframework.web.bind.annotation;\npublic @interface GetMapping {}",
                "demo/Main.java",
                """
                package demo;
                import java.util.*;
                import org.springframework.web.bind.annotation.GetMapping;
                public final class Main {
                    record Item(String name) { }
                    record Tool(String title) { }
                    record Deep(String text) { }
                    record Lost(String word, int size) { }
                    @GetMapping
                    public List<?> items(boolean verbose) {
                        List<String> names = List.of("a");
                        return verbose ? names : names.stream().map(Item::new).toList();
                    }
                    @GetMapping
                    public Map<String, ?> tools() {
                        var row = new Lost("a", 1);
                        var rows = List.of(row).stream().map(r -> r.word()).toList();
                        return Map.of("a", new Tool("a"), "b", deep(), "c", rows, "d", List.of(row).size() + row.word());
                    }
                    record Kept(String text) { }
                    record Filled(String text) { }
                    private final List<Kept> kept = List.of(new Kept("a"));
                    @GetMapping
                    public List<? extends Object> kept() {
                        return kept;
                    }
                    @GetMapping
                    public Collection<?> filled() {
                        var result = new ArrayList<Object>();
                        List.of("a").forEach(n -> result.add(new Filled(n)));
                        return result;
                    }
                    private static Deep deep() {
                        return new Deep("a");
                    }
                    public static void main(String[] args) {
                        System.out.println(new Main().items(true) + "" + new Main().tools() + new Main().kept() + new Main().filled());
                    }
                }
                """);
        assertThat(TestModels.analyzeSingleProject(dir, sources, Map.of(), false, "unread-property")
                        .findings())
                .extracting(f -> f.message())
                .containsExactly("production code fills in `Lost.size` but never reads it");
    }
}
