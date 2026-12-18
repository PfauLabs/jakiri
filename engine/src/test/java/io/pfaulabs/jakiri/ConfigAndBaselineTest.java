package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ConfigAndBaselineTest {
    @Test
    void parsesValidTomlAndSelectsRules(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("jakiri.toml"), """
                # comment
                profile = "architecture"
                ignore = ["long-file"]
                exclude = [":legacy"]
                exclude_paths = ["**/generated/**"]

                [rules.unwired-code]
                enabled = true
                """);

        var cfg = Config.resolve(dir, null);
        assertThat(cfg.profile()).isEqualTo("architecture");
        assertThat(cfg.exclude()).containsExactly(":legacy");
        var isExcluded = Config.pathExcluder(cfg);
        assertThat(isExcluded.test("app/generated/Foo.java")).isTrue();
        assertThat(isExcluded.test("app/src/Foo.java")).isFalse();

        var selected = Config.selectRules(cfg, null, List.of(), List.of(), List.of());
        assertThat(selected)
                .contains("package-cycle", "wide-directory", "unwired-code")
                .doesNotContain("long-file");

        var cliOnly = Config.selectRules(cfg, null, List.of(), List.of("long-file"), List.of());
        assertThat(cliOnly).containsExactly("long-file");
    }

    @Test
    void rejectsUnknownKeysAndDualConfig(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("jakiri.toml"), "bogus = \"yes\"\n");
        assertThatThrownBy(() -> Config.resolve(dir, null))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("unknown config key");

        Files.writeString(dir.resolve("jakiri.toml"), "profile = \"all\"\n");
        var dsl = new Configuration(
                "slop", List.of(), List.of(), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of(), null,
                Map.of(), Map.of());
        assertThatThrownBy(() -> Config.resolve(dir, dsl))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("keep one");
    }

    @Test
    void baselineRoundTrip(@TempDir Path dir) {
        var baseline = dir.resolve("baseline.json");
        var item = new Finding.Item(
                Rules.require("unwired-code"),
                "demo.Dead",
                "unreachable class `demo.Dead`",
                new Pos("src/Dead.java", 0, 4, 1, 1, 1, 5),
                List.of("0 refs"),
                "delete",
                "reflection",
                null);

        assertThat(Baseline.write(baseline, List.of(item))).isEqualTo(1);
        assertThat(Baseline.readFingerprints(baseline)).containsExactly(item.fingerprint());
    }
}
