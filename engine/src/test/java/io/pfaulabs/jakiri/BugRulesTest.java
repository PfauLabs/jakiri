package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Each file in `bugs/` is a program for the rule it is named after, which must report the lines with `// bad`, or
/// `# bad` in its configuration.
final class BugRulesTest {
    private static final String NEXT_FILE = "// file: ";

    private static Path samples() throws URISyntaxException {
        return Path.of(
                Objects.requireNonNull(BugRulesTest.class.getResource("/bugs")).toURI());
    }

    static Stream<String> rules() throws IOException, URISyntaxException {
        return namesIn(samples());
    }

    private static Stream<String> namesIn(Path folder) throws IOException {
        try (var files = Files.list(folder)) {
            return files.map(f -> f.getFileName().toString().replace(".java", "")).sorted().toList().stream();
        }
    }

    /// The classes of the frameworks that the samples use, as far as they use them.
    @TempDir
    private static Path libraries;

    @BeforeAll
    static void compileLibraries() throws IOException, URISyntaxException {
        var sources = libraries.resolve("sources");
        var arguments = new ArrayList<>(List.of("-d", libraries.toString()));
        for (var part : filesIn(samples().resolveSibling("bug-libraries.txt")).entrySet()) {
            if (!part.getValue().isBlank()) {
                var file = sources.resolve(part.getKey());
                Files.createDirectories(file.getParent());
                Files.writeString(file, part.getValue());
                arguments.add(file.toString());
            }
        }
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(new String[0])))
                .isZero();
    }

    private static Map<String, String> filesIn(Path sample) throws IOException {
        Map<String, String> sources = new TreeMap<>();
        var parts = Files.readString(sample).split(NEXT_FILE, -1);
        sources.put("demo/Main.java", parts[0]);
        for (var i = 1; i < parts.length; i++) {
            var end = parts[i].indexOf('\n');
            sources.put(parts[i].substring(0, end), parts[i].substring(end + 1));
        }
        return sources;
    }

    private static Finding.Report check(String rule, Path dir) throws IOException, URISyntaxException {
        var sources = new TreeMap<String, String>();
        for (var part : filesIn(samples().resolve(rule + ".java")).entrySet()) {
            if (part.getKey().endsWith(".java")) {
                sources.put(part.getKey(), part.getValue());
            } else {
                var file = dir.resolve("src/main/resources").resolve(part.getKey());
                Files.createDirectories(file.getParent());
                Files.writeString(file, part.getValue());
            }
        }
        return TestModels.analyzeSingleProject(
                dir, sources, Map.of(), false, List.of(libraries), List.of(), 21, Set.of(rule));
    }

    @ParameterizedTest
    @MethodSource("rules")
    void reportsTheMarkedLinesAndNoOthers(String rule, @TempDir Path dir) throws IOException, URISyntaxException {
        var expected = new ArrayList<String>();
        filesIn(samples().resolve(rule + ".java")).forEach((file, text) -> {
            var lines = text.lines().toList();
            IntStream.range(0, lines.size())
                    .filter(i -> lines.get(i).endsWith("// bad") || lines.get(i).endsWith("# bad"))
                    .forEach(i -> expected.add(Path.of(file).getFileName() + ":" + (i + 1)));
        });
        expected.sort(null);
        var findings = check(rule, dir).findings();
        assertThat(findings.stream()
                        .map(f -> Path.of(f.pos().file()).getFileName() + ":"
                                + f.pos().line())
                        .sorted()
                        .toList())
                .as("%s", findings)
                .isEqualTo(expected);
        assertThat(findings).allSatisfy(f -> {
            assertThat(f.evidence()).isNotEmpty();
            assertThat(f.message()).doesNotContain("null");
        });
    }

    static Stream<String> fixes() throws IOException, URISyntaxException {
        return namesIn(samples().resolveSibling("bug-fixes"));
    }

    /// Each file in `bug-fixes/` has a program and, behind the line `// fixed:`, what `jakiri fix` makes of it.
    @ParameterizedTest
    @MethodSource("fixes")
    void fixesTheProgram(String rule, @TempDir Path dir) throws IOException, URISyntaxException {
        var parts = Files.readString(samples().resolveSibling("bug-fixes").resolve(rule + ".java"))
                .split("// fixed:\n", -1);
        var main = dir.resolve("src/main/java/demo/Main.java");
        Files.createDirectories(main.getParent());
        Files.writeString(main, parts[0]);
        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(dir.resolve("src/main/java")))
                .classpath(List.of(libraries))
                .release(21)
                .build();
        var model = new BuildModel(dir, List.of(unit), new TreeSet<>(), List.of("demo.Main"), List.of());

        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of(rule), null, false, true);

        assertThat(summary.broken()).isEmpty();
        assertThat(Files.readString(main)).isEqualTo(parts[1]);
        assertThat(summary.fixedFindings()).isPositive();
    }

    @Test
    void everyBugRuleHasASample() throws IOException, URISyntaxException {
        var expected = new TreeSet<String>();
        Rules.ALL.stream()
                .filter(r -> r.category().equals("Bugs") && !r.name().equals("unprotected-schedule"))
                .forEach(r -> expected.add(r.name()));
        assertThat(rules().toList()).containsExactlyElementsOf(expected);
    }

    /// Each request builds a statement of its own, so each has to be changed. A parser is only set up once.
    @ParameterizedTest
    @CsvSource({
        "sql-injection, new org.springframework.jdbc.core.JdbcTemplate().update(text), 2",
        "xml-external-entities, javax.xml.stream.XMLInputFactory.newInstance().createXMLStreamReader(new java.io.StringReader(text)), 1"
    })
    void countsTheRequestsThatHaveToChange(String rule, String end, int findings, @TempDir Path dir)
            throws IOException {
        var main = """
                package demo;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public final class Main {
                    @GetMapping("/a")
                    public String a(@RequestParam String name) throws Exception {
                        return run("a" + name);
                    }
                    @GetMapping("/b")
                    public String b(@RequestParam String name) throws Exception {
                        return run("b" + name);
                    }
                    private static String run(String text) throws Exception {
                        return "" + END;
                    }
                }
                """.replace("END", end);
        var report = TestModels.analyzeSingleProject(
                dir, Map.of("demo/Main.java", main), Map.of(), false, List.of(libraries), List.of(), 21, Set.of(rule));
        assertThat(report.findings()).hasSize(findings);
    }

    /// Without cookies, the browser has nothing to send for the page of a stranger.
    @ParameterizedTest
    @CsvSource({
        "RequestHeader, HttpSecurity::disable, 0",
        "CookieValue, HttpSecurity::disable, 1",
        "RequestHeader, h -> h.disable(), 0",
        "RequestHeader, h -> {}, 1",
        "RequestHeader, HttpSecurity::disable).httpBasic(h -> {}, 1"
    })
    void openCorsNeedsSomethingThatTheBrowserSends(String source, String basic, int findings, @TempDir Path dir)
            throws IOException {
        var main = """
                package demo;
                import org.springframework.security.config.annotation.web.HttpSecurity;
                import org.springframework.security.config.http.SessionCreationPolicy;
                import org.springframework.web.bind.annotation.*;
                import org.springframework.web.servlet.config.annotation.CorsRegistration;
                @RestController
                public final class Main {
                    static String register(CorsRegistration cors, HttpSecurity http) {
                        http.httpBasic(%s);
                        cors.allowedOriginPatterns("*").allowCredentials(true);
                        return SessionCreationPolicy.STATELESS.name();
                    }
                    @GetMapping("/me")
                    public String me(@%s("token") String token) { return token; }
                    public static void main(String[] args) {
                        System.out.println(register(new CorsRegistration(), new HttpSecurity()) + new Main().me("a"));
                    }
                }
                """.formatted(basic, source);

        assertThat(TestModels.analyzeSingleProject(
                                dir,
                                Map.of("demo/Main.java", main),
                                Map.of(),
                                false,
                                List.of(libraries),
                                List.of(),
                                21,
                                Set.of("open-cors"))
                        .findings())
                .hasSize(findings);
    }

    /// The names of such classes contain the parameters of the method around them.
    @Test
    void allRulesTakeClassesInsideOfMethods(@TempDir Path dir) throws IOException {
        var main = """
                package demo;
                import java.util.*;
                import java.util.concurrent.*;
                public final class Main {
                    static List<Runnable> make(String text, Map<String, List<Integer>> map) {
                        class Local implements Runnable {
                            private final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
                            private int runs;
                            private synchronized void count() { runs++; }
                            @Override public void run() { count(); counts.put(text, counts.getOrDefault(text, 0) + 1); }
                        }
                        return List.of(new Local(), new Runnable() {
                            private String last = "";
                            @Override public void run() { last = text + map; System.out.println(last); }
                        }, () -> new Local().run());
                    }
                    public static void main(String[] args) {
                        make("a", Map.of()).forEach(Runnable::run);
                    }
                }
                """;
        var rules = new TreeSet<String>();
        Rules.ALL.stream().filter(r -> r.category().equals("Bugs")).forEach(r -> rules.add(r.name()));

        var findings = TestModels.analyzeSingleProject(
                        dir, Map.of("demo/Main.java", main), Map.of(), false, List.of(), List.of(), 21, rules)
                .findings();

        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.rule().name()).isEqualTo("lost-update");
            assertThat(f.message()).contains("`counts`");
        });
    }
}
