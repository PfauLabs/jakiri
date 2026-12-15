package io.github.onemorelint.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ModuleBoundaryAndDeterminismTest {
    private static Path repoRoot() {
        return Path.of(System.getProperty("jakiri.repoRoot"));
    }

    @Test
    void onlySemanticImportsCompilerApis() throws IOException {
        var cliSrc = repoRoot().resolve("cli/src/main/java");
        try (var walk = Files.walk(cliSrc)) {
            var files = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            assertThat(files).isNotEmpty();
            for (var f : files) {
                var text = Files.readString(f, StandardCharsets.UTF_8);
                assertThat(text)
                        .as("module boundary in %s", f)
                        .doesNotContain("import com.sun.source.")
                        .doesNotContain("import javax.tools.")
                        .doesNotContain("import javax.lang.model.");
            }
        }
    }

    @Test
    void noUnorderedHashCollectionsInMainSources() throws IOException {
        for (var module : List.of("semantic/src/main/java", "cli/src/main/java")) {
            var dir = repoRoot().resolve(module);
            try (var walk = Files.walk(dir)) {
                for (var f : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    var lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                    for (var i = 0; i < lines.size(); i++) {
                        var line = lines.get(i);
                        if (line.contains("import java.util.HashMap;") || line.contains("import java.util.HashSet;")) {
                            assertThat(line)
                                    .as("unordered collection in %s:%d", f, i + 1)
                                    .contains("// determinism: lookup only");
                        }
                    }
                }
            }
        }
    }

    @Test
    void analysisIsByteIdenticalAcrossRuns(@TempDir Path tempDir) throws IOException {
        var srcDir = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("App.java"), """
                package demo;
                public class App {
                    private int writtenOnly = 0;
                    public static void main(String[] args) {
                        new App().run();
                    }
                    void run() {
                        writtenOnly = 42;
                        try {
                            risky();
                        } catch (Exception e) {
                        }
                    }
                    void risky() throws Exception {}
                    void deadHelper() {}
                }
                """);

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main", tempDir, tempDir.resolve("build"),
                false, false, List.of(tempDir.resolve("src/main/java")), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        );
        var model = new BuildModel(tempDir, List.of(unit), Set.of(), Set.of(), List.of(), List.of(), List.of());
        var allRules = new TreeSet<>(Rules.BY_NAME.keySet());

        var r1 = Analyzer.analyze(model, Config.EMPTY, allRules, null, Map.of(), Set.of()).report();
        var r2 = Analyzer.analyze(model, Config.EMPTY, allRules, null, Map.of(), Set.of()).report();

        assertThat(r1.findings()).isNotEmpty();
        assertThat(TextRenderer.render(r1, tempDir, false, false)).isEqualTo(TextRenderer.render(r2, tempDir, false, false));
        assertThat(JsonRenderer.render(r1)).isEqualTo(JsonRenderer.render(r2));
        assertThat(SarifRenderer.render(r1)).isEqualTo(SarifRenderer.render(r2));
    }
}
