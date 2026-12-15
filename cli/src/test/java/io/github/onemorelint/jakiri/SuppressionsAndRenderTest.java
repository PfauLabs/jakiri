package io.github.onemorelint.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import io.github.onemorelint.jakiri.semantic.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SuppressionsAndRenderTest {
    @Test
    void inlineFileAnnotationAndUnusedSuppressions(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("App.java"), """
                package demo;
                public class App {
                    public static void main(String[] args) {}

                    // jakiri-ignore[unwired-code]: called by plugin reflection
                    void keptByComment() {}

                    // called via JMX
                    @SuppressWarnings("jakiri:unwired-code")
                    void keptByAnnotation() {}

                    // jakiri-ignore[unwired-code]
                    void missingReasonNotSuppressed() {}

                    // jakiri-ignore[unwired-code]: stale ignore on live method
                    public static void unusedIgnoreTarget() {}

                    static { unusedIgnoreTarget(); }
                }
                """);

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main", dir, dir.resolve("build"),
                false, false, List.of(dir.resolve("src/main/java")), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), Set.of(), List.of(), List.of(), List.of());
        var report = Analyzer.analyze(model, Config.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of()).report();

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
        assertThat(json.object("tool").requireString("name")).isEqualTo("jakiri");
        assertThat(json.intOr("count", -1)).isEqualTo(1);
        assertThat(json.intOr("suppressed", -1)).isEqualTo(2);
        assertThat(json.intOr("baselined", -1)).isZero();
        var f0 = (Json.Obj) json.array("findings").items().get(0);
        assertThat(f0.requireString("rule")).isEqualTo("unwired-code");
        assertThat(f0.requireString("severity")).isEqualTo("error");
        assertThat(f0.requireString("fingerprint")).hasSize(32);
        assertThat(f0.requireString("docs_url")).contains("docs/rules/unwired-code.md");
        assertThat(f0.requireString("suppress")).isEqualTo("// jakiri-ignore[unwired-code]: <reason>");

        var sarif = Json.parseObject(SarifRenderer.render(report));
        assertThat(sarif.requireString("version")).isEqualTo("2.1.0");
        var run = (Json.Obj) sarif.array("runs").items().get(0);
        assertThat(run.requireString("columnKind")).isEqualTo("utf16CodeUnits");
        assertThat(run.object("tool").object("driver").array("rules").items()).hasSize(Rules.ALL.size());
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
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Dead.java"), """
                // jakiri-ignore-file[unwired-code]: dynamic reflection entrypoints
                package demo;
                public class Dead {
                    void a() {}
                    void b() {}
                }
                """);

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main", dir, dir.resolve("build"),
                false, false, List.of(dir.resolve("src/main/java")), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), Set.of(), List.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                model, Config.EMPTY, new TreeSet<>(Set.of("unwired-code")), null, Map.of(), Set.of()
        ).report();

        assertThat(report.findings()).isEmpty();
        assertThat(report.suppressed()).isGreaterThanOrEqualTo(1);
    }
}
