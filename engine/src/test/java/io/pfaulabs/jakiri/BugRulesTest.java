package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Rules;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
