package io.pfaulabs.jakiri.maven3;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.BundledEngineRunner;
import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import io.pfaulabs.jakiri.maven.MavenMetadataExtractor;
import io.pfaulabs.jakiri.maven.MavenPluginConfig;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedUnitDeps;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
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
                .exposedProjects(List.of())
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

    @Test
    void analyzesMrJarOverlayAndResourceOnlyModuleEndToEnd(@TempDir Path dir) throws IOException {
        var coreDir = dir.resolve("core");
        var baseJava = coreDir.resolve("src/main/java/com/example/demo");
        var overlayJava = coreDir.resolve("src/main/java11/com/example/demo");
        Files.createDirectories(baseJava);
        Files.createDirectories(overlayJava);
        Files.writeString(baseJava.resolve("BaseEntry.java"), """
                package com.example.demo;

                public class BaseEntry {
                    public static void main(String[] args) {
                        System.out.println(baseValue());
                    }

                    static String baseValue() {
                        return "base";
                    }
                }
                """);
        Files.writeString(baseJava.resolve("NativeCallback.java"), """
                package com.example.demo;

                public class NativeCallback {
                    public static void onNativeEvent() {}
                }
                """);
        Files.writeString(overlayJava.resolve("Java11Overlay.java"), """
                package com.example.demo;

                final class Java11Overlay {
                    private static void unusedOverlayHelper() {
                        var s = "  ok  ".strip();
                        System.out.println(s);
                    }
                }
                """);

        // Resource-only native module (0 .java files, only META-INF/native-image jni-config.json)
        var nativeResDir = dir.resolve("native-res/src/main/resources");
        var jniDir = nativeResDir.resolve("META-INF/native-image/com/example/demo");
        Files.createDirectories(jniDir);
        Files.writeString(jniDir.resolve("jni-config.json"), """
                [
                  {
                    "name": "com.example.demo.NativeCallback",
                    "methods": [{"name": "onNativeEvent", "parameterTypes": []}]
                  }
                ]
                """);

        var compilerPlugin = new PluginData(
                new XmlElement("configuration", null, List.of()),
                List.of(
                        new ExecutionData(
                                "compile-java11-overlay",
                                List.of("compile"),
                                new XmlElement(
                                        "configuration",
                                        null,
                                        List.of(
                                                new XmlElement("release", "11", List.of()),
                                                new XmlElement("multiReleaseOutput", "true", List.of()),
                                                new XmlElement(
                                                        "compileSourceRoots",
                                                        null,
                                                        List.of(new XmlElement(
                                                                "compileSourceRoot",
                                                                "${project.basedir}/src/main/java11",
                                                                List.of())))))),
                        new ExecutionData(
                                "compile-java8-base",
                                List.of("compile"),
                                new XmlElement(
                                        "configuration", null, List.of(new XmlElement("release", "8", List.of()))))));
        var plugins = Map.of("org.apache.maven.plugins:maven-compiler-plugin", compilerPlugin);
        var compiler = MavenMetadataExtractor.parseCompilerConfig(plugins, Map.of(), Map.of());
        assertThat(compiler.release()).isEqualTo(8);

        var mainDeps = new ResolvedUnitDeps(List.of(), List.of(), List.of(), List.of(), List.of());
        var coreUnits = new ArrayList<UnitData>();
        coreUnits.add(MavenMetadataExtractor.buildMainUnit(
                coreDir.resolve("target"),
                List.of(coreDir.resolve("src/main/java")),
                List.of(),
                List.of(),
                List.of(),
                mainDeps,
                compiler));
        var activeOverlays = MavenMetadataExtractor.resolveActiveOverlays(
                coreDir, MavenMetadataExtractor.extractMainCompileOverlays(plugins, Map.of()), Set.of());
        coreUnits.addAll(MavenMetadataExtractor.buildOverlayUnits(
                ":core", true, activeOverlays, new TreeSet<>(Set.of("main", "test")), mainDeps, compiler.encoding()));
        assertThat(coreUnits).extracting(UnitData::sourceSet).containsExactly("main", "java11");

        var coreModule = ModuleData.builder()
                .projectPath(":core")
                .artifactId("core")
                .buildDir(coreDir.resolve("target"))
                .isLibrary(false)
                .mainClasses(List.of("com.example.demo.BaseEntry"))
                .projectDependencies(List.of())
                .exposedProjects(List.of())
                .artifacts(Map.of())
                .units(List.copyOf(coreUnits))
                .build();
        var nativeResModule = ModuleData.builder()
                .projectPath(":native-res")
                .artifactId("native-res")
                .buildDir(dir.resolve("native-res/target"))
                .isLibrary(false)
                .mainClasses(List.of())
                .projectDependencies(List.of())
                .exposedProjects(List.of())
                .artifacts(Map.of())
                .units(List.of(MavenMetadataExtractor.buildResourceOnlyMainUnit(List.of(nativeResDir), "UTF-8")))
                .build();

        var reportFile = dir.resolve("target/jakiri-mr-res.json");
        var res = JakiriMavenRunner.execute(
                JakiriMavenRunner.Mode.CHECK,
                dir,
                List.of(coreModule, nativeResModule),
                MavenPluginConfig.builder()
                        .format("json")
                        .output(reportFile.toString())
                        .only(List.of("unwired-code"))
                        .failOnFindings(false)
                        .build());
        assertThat(res.exitCode()).isEqualTo(1);
        var json = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertThat(json).contains("Java11Overlay").doesNotContain("NativeCallback");
    }

    /// MapStruct has to find what Lombok wrote, so Lombok stays in front of it.
    @Test
    void keepsTheOrderOfMaven(@TempDir Path dir) throws IOException {
        var artifacts = new ArrayList<Artifact>();
        for (var name : List.of("spring", "lombok", "mapstruct", "lombok")) {
            var file = Files.writeString(dir.resolve(name + ".jar"), "");
            artifacts.add(new DefaultArtifact("demo", name, "jar", "1").setFile(file.toFile()));
        }

        assertThat(Maven3ModelCollector.jars(artifacts))
                .extracting(path -> path.getFileName().toString())
                .containsExactly("spring.jar", "lombok.jar", "mapstruct.jar");
    }

    private static String readResource(String path) throws IOException {
        try (var in = Objects.requireNonNull(
                JakiriMaven3PluginTest.class.getResourceAsStream(path), "missing resource " + path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
