package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Rules;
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
        var nonSemanticModules = List.of(
                "engine-api/src/main/java", "engine/src/main/java", "cli/src/main/java", "gradle-plugin/src/main/java");
        for (var module : nonSemanticModules) {
            var dir = repoRoot().resolve(module);
            try (var walk = Files.walk(dir)) {
                var files = walk.filter(p -> p.toString().endsWith(".java"))
                        .sorted()
                        .toList();
                assertThat(files).as("module %s", module).isNotEmpty();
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
    }

    @Test
    void noUnorderedHashCollectionsInMainSources() throws IOException {
        var modules = List.of(
                "engine-api/src/main/java",
                "semantic/src/main/java",
                "engine/src/main/java",
                "cli/src/main/java",
                "gradle-plugin/src/main/java");
        for (var module : modules) {
            var dir = repoRoot().resolve(module);
            try (var walk = Files.walk(dir)) {
                for (var f : walk.filter(p -> p.toString().endsWith(".java"))
                        .sorted()
                        .toList()) {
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
    void everyMainPackageDeclaresNullMarkedPackageInfo() throws IOException {
        var modules = List.of(
                "engine-api/src/main/java",
                "semantic/src/main/java",
                "engine/src/main/java",
                "cli/src/main/java",
                "gradle-plugin/src/main/java");
        for (var module : modules) {
            var dir = repoRoot().resolve(module);
            var pkgDirs = new TreeSet<Path>();
            try (var walk = Files.walk(dir)) {
                for (var f : walk.filter(p -> p.toString().endsWith(".java"))
                        .sorted()
                        .toList()) {
                    var parent = f.getParent();
                    if (parent != null) {
                        pkgDirs.add(parent);
                    }
                }
            }
            assertThat(pkgDirs).as("packages in %s", module).isNotEmpty();
            for (var pkgDir : pkgDirs) {
                var pkgInfo = pkgDir.resolve("package-info.java");
                assertThat(pkgInfo)
                        .as("missing @NullMarked package-info.java in %s", pkgDir)
                        .isRegularFile();
                var text = Files.readString(pkgInfo, StandardCharsets.UTF_8);
                assertThat(text)
                        .as("@NullMarked annotation in %s", pkgInfo)
                        .contains("import org.jspecify.annotations.NullMarked;")
                        .contains("@NullMarked");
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

        var model = TestModels.singleUnitModel(tempDir);
        var allRules = new TreeSet<>(Rules.BY_NAME.keySet());

        var r1 = Analyzer.analyze(model, Configuration.EMPTY, allRules, null, Map.of(), Set.of())
                .report();
        var r2 = Analyzer.analyze(model, Configuration.EMPTY, allRules, null, Map.of(), Set.of())
                .report();

        assertThat(r1.findings()).isNotEmpty();
        assertThat(TextRenderer.render(r1, tempDir, false, false))
                .isEqualTo(TextRenderer.render(r2, tempDir, false, false));
        assertThat(JsonRenderer.render(r1)).isEqualTo(JsonRenderer.render(r2));
        assertThat(SarifRenderer.render(r1)).isEqualTo(SarifRenderer.render(r2));
    }
}
