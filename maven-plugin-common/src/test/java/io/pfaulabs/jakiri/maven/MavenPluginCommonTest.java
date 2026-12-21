package io.pfaulabs.jakiri.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MavenPluginCommonTest {

    @Test
    void extractsCompilerConfigMainClassesLibraryFlagAndExcludes() {
        var compilerPlugin = new PluginData(
                "org.apache.maven.plugins:maven-compiler-plugin",
                el(
                        "configuration",
                        el("release", "17"),
                        el("parameters", "true"),
                        el(
                                "compilerArgs",
                                el("arg", "-Werror"),
                                el("arg", "-Aopt=1"),
                                el("arg", "--add-exports"),
                                el("arg", "java.base/sun.nio.ch=ALL-UNNAMED")),
                        el(
                                "annotationProcessorPaths",
                                el("path", el("groupId", "org.projectlombok"), el("artifactId", "lombok")))),
                List.of(new ExecutionData(
                        "default-compile", List.of("compile"), el("configuration", el("release", "21")))));
        var bootPlugin = new PluginData(
                "org.springframework.boot:spring-boot-maven-plugin",
                el("configuration", el("mainClass", "demo.Application")),
                List.of());
        var plugins = Map.of(compilerPlugin.ga(), compilerPlugin, bootPlugin.ga(), bootPlugin);
        var props = Map.of("project.build.sourceEncoding", "UTF-8", "maven.compiler.testRelease", "21");
        var managed = Map.of("org.projectlombok:lombok", "1.18.42");

        var cfg = MavenMetadataExtractor.parseCompilerConfig(plugins, props, managed);
        assertThat(cfg.release()).isEqualTo(21);
        assertThat(cfg.testRelease()).isEqualTo(21);
        assertThat(cfg.encoding()).isEqualTo("UTF-8");
        assertThat(cfg.mainArgs())
                .containsExactly("-parameters", "-Aopt=1", "--add-exports", "java.base/sun.nio.ch=ALL-UNNAMED")
                .doesNotContain("-Werror");
        assertThat(cfg.mainApPaths()).hasSize(1);
        assertThat(cfg.mainApPaths().getFirst().gav()).isEqualTo("org.projectlombok:lombok:1.18.42");

        var mainClasses = MavenMetadataExtractor.extractMainClasses(plugins, props);
        assertThat(mainClasses).containsExactly("demo.Application");
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", plugins, mainClasses, true))
                .isFalse();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", Map.of(), List.of(), true))
                .isTrue();
        assertThat(MavenMetadataExtractor.detectIsLibrary("war", Map.of(), List.of(), true))
                .isFalse();

        var modules = List.of(
                ModuleData.builder()
                        .projectPath(":")
                        .artifactId("root")
                        .buildDir(Path.of("target"))
                        .mainClasses(List.of())
                        .projectDependencies(List.of())
                        .artifacts(Map.of())
                        .units(List.of())
                        .build(),
                ModuleData.builder()
                        .projectPath(":services:legacy")
                        .artifactId("legacy-svc")
                        .buildDir(Path.of("services/legacy/target"))
                        .mainClasses(List.of())
                        .projectDependencies(List.of())
                        .artifacts(Map.of())
                        .units(List.of())
                        .build());
        assertThat(MavenMetadataExtractor.normalizeExcludes(List.of("legacy-svc, :bench"), modules))
                .containsExactly(":bench", ":services:legacy");
    }

    @Test
    void detectsProcessorJarsSkipsAptGeneratedDirsAndWritesModelJson(@TempDir Path dir) throws IOException {
        var plainJar = dir.resolve("plain.jar");
        var apJar = dir.resolve("ap.jar");
        writeJar(plainJar, false);
        writeJar(apJar, true);

        var cache = new TreeMap<Path, Boolean>();
        assertThat(MavenMetadataExtractor.isAnnotationProcessorJar(plainJar, cache))
                .isFalse();
        assertThat(MavenMetadataExtractor.isAnnotationProcessorJar(apJar, cache))
                .isTrue();

        var genBase = dir.resolve("target/generated-sources");
        var proto = genBase.resolve("protobuf");
        var apt = genBase.resolve("annotations");
        Files.createDirectories(proto);
        Files.createDirectories(apt);
        assertThat(MavenMetadataExtractor.collectGeneratedDirs(genBase, true))
                .containsExactly(proto.toAbsolutePath().normalize());
        assertThat(MavenMetadataExtractor.collectGeneratedDirs(genBase, false))
                .containsExactlyInAnyOrder(
                        proto.toAbsolutePath().normalize(), apt.toAbsolutePath().normalize());

        var unit = UnitData.builder()
                .sourceSet("java21")
                .javaDirs(List.of(dir.resolve("src/main/java21")))
                .generatedDirs(List.of())
                .otherSourceDirs(List.of())
                .otherClassesDirs(List.of())
                .resourceDirs(List.of())
                .classpath(List.of(plainJar))
                .annotationProcessorPath(List.of(apJar))
                .dependencies(List.of(":core/main"))
                .projectVariants(List.of(new ProjectVariant(":core", "main")))
                .externalArtifacts(List.of("org.example:plain:1.0.0"))
                .release(21)
                .encoding("UTF-8")
                .compilerArgs(List.of("-parameters"))
                .build();
        var module = ModuleData.builder()
                .projectPath(":app")
                .artifactId("app")
                .buildDir(dir.resolve("target"))
                .isLibrary(false)
                .mainClasses(List.of("demo.App"))
                .projectDependencies(List.of(":core"))
                .artifacts(Map.of("main", List.of(dir.resolve("target/classes"))))
                .units(List.of(unit))
                .build();

        var modelDir = dir.resolve("model");
        MavenModelJsonWriter.writeModelDir(modelDir, "0.5.8", List.of(module));
        var json = Files.readString(modelDir.resolve("app.json"), StandardCharsets.UTF_8);
        assertThat(json)
                .contains(
                        "\"formatVersion\":2",
                        "\"jakiriVersion\":\"0.5.8\"",
                        "\"projectPath\":\":app\"",
                        "\"sourceSet\":\"java21\"",
                        "\"release\":21",
                        "\"project\":\":core\",\"variant\":\"main\"");
    }

    private static XmlElement el(String name, String value) {
        return new XmlElement(name, value, List.of());
    }

    private static XmlElement el(String name, XmlElement... children) {
        return new XmlElement(name, null, List.of(children));
    }

    private static void writeJar(Path jarPath, boolean hasProcessor) throws IOException {
        try (var jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            if (hasProcessor) {
                jos.putNextEntry(new JarEntry("META-INF/services/javax.annotation.processing.Processor"));
                jos.write("demo.Proc\n".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
