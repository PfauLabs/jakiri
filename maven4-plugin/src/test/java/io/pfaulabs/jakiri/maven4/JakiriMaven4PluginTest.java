package io.pfaulabs.jakiri.maven4;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.BundledEngineRunner;
import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import io.pfaulabs.jakiri.maven.MavenMetadataExtractor;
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
import org.apache.maven.api.di.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JakiriMaven4PluginTest {

    @Test
    void packagesValidMaven4DescriptorDiFactoriesAndAnalyzesMultiReleaseUnit(@TempDir Path dir) throws Exception {
        var version = BundledEngineRunner.bundledVersion();
        var pluginXml = readResource("/META-INF/maven/plugin.xml");
        assertThat(pluginXml)
                .startsWith("<?xml")
                .contains(
                        "http://maven.apache.org/PLUGIN/2.0.0",
                        "xsi:schemaLocation=",
                        "<artifactId>jakiri-maven4-plugin</artifactId>",
                        "<version>" + version + "</version>",
                        "<goal>check</goal>",
                        "<goal>fix</goal>",
                        "<goal>baseline</goal>");

        var diIndex = readResource("/META-INF/maven/org.apache.maven.api.di.Inject");
        assertThat(diIndex)
                .contains(
                        "io.pfaulabs.jakiri.maven4.JakiriCheckMojoFactory",
                        "io.pfaulabs.jakiri.maven4.JakiriFixMojoFactory",
                        "io.pfaulabs.jakiri.maven4.JakiriBaselineMojoFactory");

        var checkFactory = Class.forName("io.pfaulabs.jakiri.maven4.JakiriCheckMojoFactory");
        var named = checkFactory.getAnnotation(Named.class);
        assertThat(named).isNotNull();
        assertThat(named.value()).isEqualTo("io.pfaulabs:jakiri-maven4-plugin:" + version + ":check");

        // Verify multi-release java21 unit depending on :/main runs cleanly through bundled engine
        var mainDir = dir.resolve("src/main/java/demo");
        var mrDir = dir.resolve("src/main/java21/demo");
        Files.createDirectories(mainDir);
        Files.createDirectories(mrDir);
        Files.writeString(mainDir.resolve("Base.java"), """
                package demo;

                public class Base {
                    public static void main(String[] args) {
                        System.out.println(value());
                    }

                    static String value() {
                        return "v17";
                    }
                }
                """);
        Files.writeString(mrDir.resolve("ModernHelper.java"), """
                package demo;

                final class ModernHelper {
                    private static void deadMrMethod() {}
                }
                """);

        var module = ModuleData.builder()
                .projectPath(":")
                .artifactId("m4-mr")
                .buildDir(dir.resolve("target"))
                .isLibrary(false)
                .mainClasses(List.of("demo.Base"))
                .projectDependencies(List.of())
                .exposedProjects(List.of())
                .artifacts(Map.of())
                .units(List.of(
                        UnitData.builder()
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
                                .release(17)
                                .encoding("UTF-8")
                                .compilerArgs(List.of())
                                .build(),
                        UnitData.builder()
                                .sourceSet("java21")
                                .javaDirs(List.of(dir.resolve("src/main/java21")))
                                .generatedDirs(List.of())
                                .otherSourceDirs(List.of())
                                .otherClassesDirs(List.of())
                                .resourceDirs(List.of())
                                .classpath(List.of())
                                .annotationProcessorPath(List.of())
                                .dependencies(List.of(":/main"))
                                .projectVariants(List.of())
                                .externalArtifacts(List.of())
                                .release(21)
                                .encoding("UTF-8")
                                .compilerArgs(List.of())
                                .build()))
                .build();

        var reportFile = dir.resolve("target/jakiri-m4.json");
        var res = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.CHECK,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .format("json")
                        .output(reportFile.toString())
                        .only(List.of("unwired-code"))
                        .failOnFindings(false)
                        .build());
        assertThat(res.exitCode()).isEqualTo(1);
        assertThat(res.failedBuild()).isFalse();
        assertThat(Files.readString(reportFile, StandardCharsets.UTF_8)).contains("ModernHelper");
    }

    @Test
    void analyzesResourceOnlyModuleCleanlyInMaven4Engine(@TempDir Path dir) throws IOException {
        var resDir = dir.resolve("src/main/resources");
        var metaDir = resDir.resolve("META-INF/native-image/demo");
        Files.createDirectories(metaDir);
        Files.writeString(metaDir.resolve("jni-config.json"), "[]\n");

        var module = ModuleData.builder()
                .projectPath(":")
                .artifactId("native-only")
                .buildDir(dir.resolve("target"))
                .isLibrary(true)
                .mainClasses(List.of())
                .projectDependencies(List.of())
                .exposedProjects(List.of())
                .artifacts(Map.of())
                .units(List.of(MavenMetadataExtractor.buildResourceOnlyMainUnit(List.of(resDir), "UTF-8")))
                .build();

        var res = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.CHECK,
                dir,
                List.of(module),
                MavenPluginConfig.builder()
                        .only(List.of("unwired-code"))
                        .failOnFindings(true)
                        .build());
        assertThat(res.exitCode()).isZero();
        assertThat(res.failedBuild()).isFalse();
    }

    private static String readResource(String path) throws IOException {
        try (var in = Objects.requireNonNull(
                JakiriMaven4PluginTest.class.getResourceAsStream(path), "missing resource " + path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
