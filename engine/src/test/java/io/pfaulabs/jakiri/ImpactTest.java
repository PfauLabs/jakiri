package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Impact;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ImpactTest {
    private static Finding.Item finding(String rule, int line) {
        return Finding.Item.builder()
                .rule(Rules.require(rule))
                .key(rule + line)
                .message("a problem in line " + line)
                .pos(new Pos("Main.java", 0, 1, line, 1, line, 2))
                .evidence(List.of("because"))
                .fix("change it")
                .legitIf("it is fine")
                .build();
    }

    private static List<Finding.Item> some() {
        var findings = new ArrayList<Finding.Item>();
        for (var line = 1; line <= 20; line++) {
            findings.add(finding("overwide-visibility", line));
        }
        findings.add(finding("query-in-loop", 30));
        findings.add(finding("missing-timeout", 31));
        findings.add(finding("missing-timeout", 32));
        findings.add(finding("sql-injection", 33));
        findings.add(finding("sql-injection", 34));
        findings.add(finding("sql-injection", 35));
        return findings;
    }

    @Test
    void knowsAllUrgentRules() {
        var places = Rules.ALL.stream()
                .filter(r -> Impact.of(r) == Impact.HIGH)
                .map(Impact::urgency)
                .sorted()
                .toList();
        // A name that is no rule would leave a gap.
        assertThat(places)
                .hasSizeGreaterThan(30)
                .isEqualTo(IntStream.range(0, places.size()).boxed().toList());
        assertThat(Rules.ALL.stream().filter(r -> Impact.of(r) == Impact.MEDIUM))
                .allMatch(r -> Impact.urgency(r) == places.size());
        assertThat(Impact.of(Rules.require("query-in-loop"))).isEqualTo(Impact.MEDIUM);
        assertThat(Impact.of(Rules.require("long-file"))).isEqualTo(Impact.LOW);
    }

    /// One of each rule before the second of any, and nothing about the looks of the code.
    @Test
    void picksTheWorstOfDifferentRules() {
        assertThat(FirstFindings.in(some())).extracting(f -> f.pos().line()).containsExactly(33, 31, 30, 34, 32);
    }

    @Test
    void picksNothingFromAFew() {
        assertThat(FirstFindings.in(List.of(finding("sql-injection", 1), finding("long-file", 1))))
                .isEmpty();
    }

    @Test
    void endsWithTheWorst(@TempDir Path dir) {
        var text = TextRenderer.render(new Finding.Report(some(), List.of(), 0, 0, 0, null), dir, false, false);

        assertThat(text).endsWith("""
                look at these first:
                  sql-injection: a problem in line 33
                    --> Main.java:33:1
                  missing-timeout: a problem in line 31
                    --> Main.java:31:1
                  query-in-loop: a problem in line 30
                    --> Main.java:30:1
                  sql-injection: a problem in line 34
                    --> Main.java:34:1
                  missing-timeout: a problem in line 32
                    --> Main.java:32:1

                26 findings in 1 file, 6 bugs
                """);
    }
}
