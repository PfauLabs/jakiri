package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Rules;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SuppressionsAndRenderTest {
    @Test
    void inlineFileAnnotationAndUnusedSuppressions(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(dir, "suppressions/App.java", "unwired-code");

        assertThat(report.suppressed()).isEqualTo(2);
        assertThat(report.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("missingReasonNotSuppressed"));
        assertThat(report.notes())
                .anySatisfy(n -> assertThat(n.message()).contains("has no reason"))
                .anySatisfy(n -> {
                    assertThat(n.message()).contains("unused jakiri-ignore[unwired-code]");
                    assertThat(n.unusedSuppression()).isNotNull();
                });

        var json = Json.parseObject(JsonRenderer.render(report));
        assertThat(json.intOr("schema_version", -1)).isEqualTo(1);
        var tool = json.object("tool");
        assertThat(tool).isNotNull();
        assertThat(tool.requireString("name")).isEqualTo("jakiri");
        assertThat(json.intOr("count", -1)).isEqualTo(1);
        assertThat(json.intOr("suppressed", -1)).isEqualTo(2);
        assertThat(json.intOr("baselined", -1)).isZero();
        assertThat(json.intOr("preexisting", -1)).isZero();
        var f0 = (Json.Obj) json.array("findings").items().get(0);
        assertThat(f0.requireString("rule")).isEqualTo("unwired-code");
        assertThat(f0.requireString("severity")).isEqualTo("error");
        assertThat(f0.requireString("impact")).isEqualTo("low");
        assertThat(f0.requireString("fingerprint")).hasSize(32);
        assertThat(f0.requireString("docs_url")).contains("docs/rules/unwired-code.md");
        assertThat(f0.requireString("suppress")).isEqualTo("// jakiri-ignore[unwired-code]: <reason>");

        var sarif = Json.parseObject(SarifRenderer.render(report));
        assertThat(sarif.requireString("version")).isEqualTo("2.1.0");
        var run = (Json.Obj) sarif.array("runs").items().get(0);
        assertThat(run.requireString("columnKind")).isEqualTo("utf16CodeUnits");
        var sarifTool = run.object("tool");
        assertThat(sarifTool).isNotNull();
        var driver = sarifTool.object("driver");
        assertThat(driver).isNotNull();
        assertThat(driver.array("rules").items()).hasSize(Rules.ALL.size());
        assertThat(run.array("results").items()).hasSize(1);

        var text = TextRenderer.render(report, dir, false, false);
        assertThat(text)
                .contains("error[unwired-code]:")
                .contains("= evidence:")
                .contains("= fix:")
                .contains("= legit if:")
                .contains("1 finding in 1 file (2 suppressed)")
                .contains("`jakiri fix`");
    }

    @Test
    void fileWideSuppressionSilencesWholeFile(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(dir, "suppressions/Dead.java", "unwired-code");

        assertThat(report.findings()).isEmpty();
        assertThat(report.suppressed()).isGreaterThanOrEqualTo(1);
    }
}
