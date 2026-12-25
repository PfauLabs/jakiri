package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Rules;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Each file in {@code bugs/} is a program for the rule it is named after, which must report the lines with {@code // bad}. */
final class BugRulesTest {
    private static final String NEXT_FILE = "// file: ";

    private static Path samples() throws URISyntaxException {
        return Path.of(
                Objects.requireNonNull(BugRulesTest.class.getResource("/bugs")).toURI());
    }

    static Stream<String> rules() throws IOException, URISyntaxException {
        try (var files = Files.list(samples())) {
            return files.map(f -> f.getFileName().toString().replace(".java", "")).sorted().toList().stream();
        }
    }

    private static Finding.Report check(String rule, Path dir) throws IOException, URISyntaxException {
        Map<String, String> sources = new TreeMap<>();
        var parts = Files.readString(samples().resolve(rule + ".java")).split(NEXT_FILE, -1);
        sources.put("demo/Main.java", parts[0]);
        for (var i = 1; i < parts.length; i++) {
            var end = parts[i].indexOf('\n');
            sources.put(parts[i].substring(0, end), parts[i].substring(end + 1));
        }
        return TestModels.analyzeSingleProject(dir, sources, Map.of(), false, rule);
    }

    @ParameterizedTest
    @MethodSource("rules")
    void reportsTheMarkedLinesAndNoOthers(String rule, @TempDir Path dir) throws IOException, URISyntaxException {
        var lines = Files.readAllLines(samples().resolve(rule + ".java"));
        var expected = IntStream.range(0, lines.size())
                .filter(i -> lines.get(i).endsWith("// bad"))
                .mapToObj(i -> i + 1)
                .toList();
        var findings = check(rule, dir).findings();
        assertThat(findings.stream().map(f -> f.pos().line()).sorted().toList())
                .as("%s", findings)
                .isEqualTo(expected);
        assertThat(findings).allSatisfy(f -> {
            assertThat(f.evidence()).isNotEmpty();
            assertThat(f.message()).doesNotContain("null");
        });
    }

    @Test
    void everyBugRuleHasASample() throws IOException, URISyntaxException {
        var expected = new TreeSet<String>();
        Rules.ALL.stream()
                .filter(r -> r.category().equals("Bugs") && !r.name().equals("unprotected-schedule"))
                .forEach(r -> expected.add(r.name()));
        assertThat(rules().toList()).containsExactlyElementsOf(expected);
    }

    /** The names of such classes contain the parameters of the method around them. */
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
