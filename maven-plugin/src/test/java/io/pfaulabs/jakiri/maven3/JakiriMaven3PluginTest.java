package io.pfaulabs.jakiri.maven3;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.BundledEngineRunner;
import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import io.pfaulabs.jakiri.maven.MavenPluginConfig;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JakiriMaven3PluginTest {

    @Test
    void packagesValidMaven3DescriptorAndRunsBundledEngineEndToEnd(@TempDir Path dir) throws IOException {
        var pluginXml = readResource("/META-INF/maven/plugin.xml");
        assertThat(pluginXml)
                .startsWith("<?xml")
                .contains(
                        "<artifactId>jakiri-maven-plugin</artifactId>",
                        "<goal>check</goal>",
                        "<goal>fix</goal>",
                        "<goal>baseline</goal>",
                        "io.pfaulabs.jakiri.maven3.JakiriCheckMojo",
                        "io.pfaulabs.jakiri.maven3.JakiriFixMojo",
                        "io.pfaulabs.jakiri.maven3.JakiriBaselineMojo",
                        "org.apache.maven.project.ProjectDependenciesResolver",
                        "org.eclipse.aether.RepositorySystem");
        assertThat(BundledEngineRunner.bundledVersion()).isNotBlank();

        var srcDir = dir.resolve("src/main/java/demo");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("App.java"), """
                package demo;

                public class App {
                    public static void main(String[] args) {}

                    private static void deadMethod() {}
                }
                """);

        var module = ModuleData.builder()
                .projectPath(":")
                .artifactId("sample")
                .buildDir(dir.resolve("target"))
                .isLibrary(false)
                .mainClasses(List.of("demo.App"))
                .projectDependencies(List.of())
                .artifacts(Map.of())
                .units(List.of(UnitData.builder()
                        .sourceSet("main")
                        .javaDirs(List.of(dir.resolve("src/main/java")))
                        .generatedDirs(List.of())
                        .otherSourceDirs(List.of())
                        .otherClassesDirs(List.of())
                        .resourceDirs(List.of())
                        .classpath(List.of())
                        .annotationProcessorPath(List.of())
                        .dependencies(List.of())
                        .projectVariants(List.of())
                        .externalArtifacts(List.of())
                        .release(21)
                        .encoding("UTF-8")
                        .compilerArgs(List.of())
                        .build()))
                .build();

        var reportFile = dir.resolve("target/jakiri.json");
        var checkRes = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.CHECK,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .format("json")
                        .output(reportFile.toString())
                        .only(List.of("unwired-code"))
                        .failOnFindings(true)
                        .build());
        assertThat(checkRes.exitCode()).isEqualTo(1);
        assertThat(checkRes.failedBuild()).isTrue();
        assertThat(Files.readString(reportFile, StandardCharsets.UTF_8)).contains("deadMethod");

        // Record baseline then verify clean pass against it
        var baselineFile = dir.resolve("jakiri-baseline.json");
        var baseRes = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.BASELINE,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .only(List.of("unwired-code"))
                        .writeBaseline(baselineFile.toString())
                        .build());
        assertThat(baseRes.exitCode()).isZero();
        assertThat(baselineFile).isRegularFile();

        var cleanRes = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.CHECK,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .only(List.of("unwired-code"))
                        .baseline(baselineFile.toString())
                        .failOnFindings(true)
                        .build());
        assertThat(cleanRes.exitCode()).isZero();
        assertThat(cleanRes.failedBuild()).isFalse();

        // Preview fix succeeds cleanly without touching source files
        var fixRes = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.FIX,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .only(List.of("unwired-code"))
                        .preview(true)
                        .allowDirty(true)
                        .build());
        assertThat(fixRes.failedBuild()).isFalse();
        assertThat(Files.readString(srcDir.resolve("App.java"))).contains("deadMethod");
    }

    private static String readResource(String path) throws IOException {
        try (var in = Objects.requireNonNull(
                JakiriMaven3PluginTest.class.getResourceAsStream(path), "missing resource " + path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
