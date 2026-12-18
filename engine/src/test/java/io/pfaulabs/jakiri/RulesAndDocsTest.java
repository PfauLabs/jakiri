package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Rules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

final class RulesAndDocsTest {
    private static Path repoRoot() {
        var prop = System.getProperty("jakiri.repoRoot");
        assertThat(prop).as("jakiri.repoRoot system property").isNotNull();
        return Path.of(prop);
    }

    @Test
    void everyRuleHasMatchingDocsPage() throws IOException {
        var root = repoRoot();
        for (var rule : Rules.ALL) {
            var doc = root.resolve(rule.docsPath());
            assertThat(doc).isRegularFile();
            var text = Files.readString(doc, StandardCharsets.UTF_8);
            var meta = "**Profile:** " + rule.profile().id()
                    + " · **Severity:** " + rule.severity().id()
                    + " · **Category:** " + rule.category();

            assertThat(text)
                    .startsWith("# " + rule.name() + "\n")
                    .contains(meta)
                    .contains("jakiri-ignore")
                    .contains("[" + rule.name() + "]");
            assertThat(rule.docsUrl()).isEqualTo(Rules.DOCS_BASE + "/docs/rules/" + rule.name() + ".md");
        }
    }

    @Test
    void analyzerRegistersEveryRule() {
        assertThat(Analyzer.registeredRuleNames()).isEqualTo(Rules.BY_NAME.keySet());
    }

    @Test
    void fingerprintIsStable32HexChars() {
        var fp1 = Rules.fingerprint("unwired-code", "com.example.Foo");
        var fp2 = Rules.fingerprint("unwired-code", "com.example.Foo");
        var fp3 = Rules.fingerprint("unwired-code", "com.example.Bar");

        assertThat(fp1).hasSize(32).matches("[0-9a-f]{32}").isEqualTo(fp2).isNotEqualTo(fp3);
    }
}
