package io.pfaulabs.jakiri.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.MavenPluginModels.CompileOverlay;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedUnitDeps;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MavenPluginCommonTest {

    @Test
    void extractsCompilerConfigMainClassesLibraryFlagAndExcludes() {
        var compilerPlugin = new PluginData(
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
        var bootPlugin = new PluginData(el("configuration", el("mainClass", "demo.Application")), List.of());
        var plugins = Map.of(
                "org.apache.maven.plugins:maven-compiler-plugin",
                compilerPlugin,
                "org.springframework.boot:spring-boot-maven-plugin",
                bootPlugin);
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
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", plugins, true)).isFalse();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", Map.of(), true))
                .isTrue();
        assertThat(MavenMetadataExtractor.detectIsLibrary("war", Map.of(), true))
                .isFalse();

        var modules = List.of(
                ModuleData.builder()
                        .projectPath(":")
                        .artifactId("root")
                        .buildDir(Path.of("target"))
                        .mainClasses(List.of())
                        .projectDependencies(List.of())
                        .exposedProjects(List.of())
                        .artifacts(Map.of())
                        .units(List.of())
                        .build(),
                ModuleData.builder()
                        .projectPath(":services:legacy")
                        .artifactId("legacy-svc")
                        .buildDir(Path.of("services/legacy/target"))
                        .mainClasses(List.of())
                        .projectDependencies(List.of())
                        .exposedProjects(List.of())
                        .artifacts(Map.of())
                        .units(List.of())
                        .build());
        assertThat(MavenMetadataExtractor.normalizeExcludes(List.of("legacy-svc, :bench"), modules))
                .containsExactly(":bench", ":services:legacy");
    }

    @Test
    void mainClassMakesDeployedModuleAnApplicationOnlyInRunnableFatJar() {
        var archive = el("archive", el("manifest", el("mainClass", "demo.Cli")));
        var jar = Map.of(
                "org.apache.maven.plugins:maven-jar-plugin", new PluginData(el("configuration", archive), List.of()));
        var generator = Map.of(
                "org.codehaus.mojo:exec-maven-plugin",
                new PluginData(el("configuration", el("mainClass", "demo.Generator")), List.of()));
        var assembly = Map.of(
                "org.apache.maven.plugins:maven-assembly-plugin",
                new PluginData(el("configuration", archive), List.of()));
        var centralAndAssembly = new TreeMap<>(assembly);
        centralAndAssembly.put("org.sonatype.central:central-publishing-maven-plugin", new PluginData(null, List.of()));

        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", jar, true)).isTrue();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", jar, false)).isFalse();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", generator, true))
                .isTrue();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", assembly, true))
                .isFalse();
        assertThat(MavenMetadataExtractor.detectIsLibrary("jar", centralAndAssembly, false))
                .isTrue();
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
                .exposedProjects(List.of(":core"))
                .artifacts(Map.of("main", List.of(dir.resolve("target/classes"))))
                .units(List.of(unit))
                .build();

        var modelDir = dir.resolve("model");
        MavenModelJsonWriter.writeModelDir(modelDir, "0.5.8", List.of(module));
        var json = Files.readString(modelDir.resolve("app.json"), StandardCharsets.UTF_8);
        assertThat(json)
                .contains("\"exposedProjects\":[\":core\"]")
                .contains(
                        "\"formatVersion\":2",
                        "\"jakiriVersion\":\"0.5.8\"",
                        "\"projectPath\":\":app\"",
                        "\"sourceSet\":\"java21\"",
                        "\"release\":21",
                        "\"project\":\":core\",\"variant\":\"main\"");
    }

    @Test
    void skipsOverlayExecutionsInBaseCompilerConfigAndExtractsOverlays() {
        var compilerPlugin = new PluginData(
                el("configuration", el("encoding", "UTF-8"), el("compilerArgs", el("arg", "-Abase=1"))),
                List.of(
                        new ExecutionData("default-compile", List.of("compile"), null),
                        new ExecutionData(
                                "compile-java11-overlay",
                                List.of("compile"),
                                el(
                                        "configuration",
                                        el("release", "11"),
                                        el("multiReleaseOutput", "true"),
                                        el(
                                                "compileSourceRoots",
                                                el("compileSourceRoot", "${project.basedir}/src/main/java11")),
                                        el("compilerArgs", el("arg", "-Aoverlay=1")))),
                        new ExecutionData(
                                "compile-mr-only-flag",
                                List.of("compile"),
                                el("configuration", el("release", "17"), el("multiReleaseOutput", "true"))),
                        new ExecutionData(
                                "compile-java8-base", List.of("compile"), el("configuration", el("release", "8"))),
                        new ExecutionData(
                                "compile-java11-tests",
                                List.of("testCompile"),
                                el("configuration", el("release", "11")))));
        var plugins = Map.of("org.apache.maven.plugins:maven-compiler-plugin", compilerPlugin);

        var cfg = MavenMetadataExtractor.parseCompilerConfig(plugins, Map.of(), Map.of());
        assertThat(cfg.release()).isEqualTo(8);
        assertThat(cfg.testRelease()).isEqualTo(11);
        assertThat(cfg.mainArgs()).containsExactly("-Abase=1");

        var overlays = MavenMetadataExtractor.extractMainCompileOverlays(plugins, Map.of());
        assertThat(overlays)
                .containsExactly(new CompileOverlay(
                        "compile-java11-overlay",
                        List.of("${project.basedir}/src/main/java11"),
                        11,
                        null,
                        null,
                        List.of("-Abase=1", "-Aoverlay=1")));

        // Negative: overlay without a base compile execution must NOT override top-level release=8,
        // and an overlay with <source>/<target> must not inherit top-level <release>.
        var overlayOnlyPlugin = new PluginData(
                el("configuration", el("release", "8")),
                List.of(new ExecutionData(
                        "compile-java17-source-target",
                        List.of("compile"),
                        el(
                                "configuration",
                                el("source", "17"),
                                el("target", "17"),
                                el("compileSourceRoots", el("compileSourceRoot", "src/main/java17"))))));
        var overlayOnlyPlugins = Map.of("org.apache.maven.plugins:maven-compiler-plugin", overlayOnlyPlugin);
        assertThat(MavenMetadataExtractor.parseCompilerConfig(overlayOnlyPlugins, Map.of(), Map.of())
                        .release())
                .isEqualTo(8);
        assertThat(MavenMetadataExtractor.extractMainCompileOverlays(overlayOnlyPlugins, Map.of()))
                .containsExactly(new CompileOverlay(
                        "compile-java17-source-target", List.of("src/main/java17"), null, "17", "17", List.of()));
    }

    @Test
    void resolvesActiveOverlaysDeduplicatesAndBuildsOverlayUnits(@TempDir Path dir) throws IOException {
        var java11Dir = dir.resolve("src/main/java11");
        var java17EmptyDir = dir.resolve("src/main/java17");
        var java21Dir = dir.resolve("src/main/java21");
        var customDir = dir.resolve("src/main/custom");
        Files.createDirectories(java11Dir.resolve("demo"));
        Files.createDirectories(java17EmptyDir);
        Files.createDirectories(java21Dir.resolve("demo"));
        Files.createDirectories(customDir.resolve("demo"));
        Files.writeString(java11Dir.resolve("demo/V11.java"), "package demo; class V11 {}\n");
        Files.writeString(java21Dir.resolve("demo/V21.java"), "package demo; class V21 {}\n");
        Files.writeString(customDir.resolve("demo/Custom.java"), "package demo; class Custom {}\n");

        var overlays = List.of(
                new CompileOverlay(
                        "compile-java11-overlay", List.of("src/main/java11"), 11, null, null, List.of("-parameters")),
                new CompileOverlay("compile-java17-empty", List.of("src/main/java17"), 17, null, null, List.of()),
                new CompileOverlay("compile-missing", List.of("src/main/java99"), 99, null, null, List.of()),
                new CompileOverlay(
                        "compile-java21-dup",
                        List.of(java21Dir.toAbsolutePath().toString()),
                        21,
                        null,
                        null,
                        List.of()),
                new CompileOverlay(
                        "compile.custom/overlay",
                        List.of("${project.basedir}/src/main/custom"),
                        null,
                        "11",
                        "11",
                        List.of()));

        var excludedDirs = Set.of(java21Dir.toAbsolutePath().normalize());
        var active = MavenMetadataExtractor.resolveActiveOverlays(dir, overlays, excludedDirs);
        assertThat(active).hasSize(2);
        assertThat(active.get(0).overlay().id()).isEqualTo("compile-java11-overlay");
        assertThat(active.get(0).sourceDirs())
                .containsExactly(java11Dir.toAbsolutePath().normalize());
        assertThat(active.get(1).overlay().id()).isEqualTo("compile.custom/overlay");
        assertThat(active.get(1).sourceDirs())
                .containsExactly(customDir.toAbsolutePath().normalize());

        var mainDeps = new ResolvedUnitDeps(
                List.of(dir.resolve("dep.jar")),
                List.of(),
                List.of(":core/main"),
                List.of(new ProjectVariant(":core", "main")),
                List.of("org.example:core:1.0.0"));

        var unitsWithMain = MavenMetadataExtractor.buildOverlayUnits(
                ":app", true, active, new TreeSet<>(Set.of("main", "test")), mainDeps, "UTF-8");
        assertThat(unitsWithMain).hasSize(2);
        assertThat(unitsWithMain.get(0).sourceSet()).isEqualTo("java11");
        assertThat(unitsWithMain.get(0).release()).isEqualTo(11);
        assertThat(unitsWithMain.get(0).dependencies()).containsExactly(":app/main", ":core/main");
        assertThat(unitsWithMain.get(0).externalArtifacts()).containsExactly("org.example:core:1.0.0");
        assertThat(unitsWithMain.get(0).compilerArgs()).containsExactly("-parameters");
        assertThat(unitsWithMain.get(1).sourceSet()).isEqualTo("compile_custom_overlay");
        assertThat(unitsWithMain.get(1).release()).isNull();
        assertThat(unitsWithMain.get(1).sourceCompatibility()).isEqualTo("11");
        assertThat(unitsWithMain.get(1).targetCompatibility()).isEqualTo("11");

        // When hasMain is false, overlay units still build cleanly without a self main dependency.
        var unitsWithoutMain = MavenMetadataExtractor.buildOverlayUnits(
                ":app", false, active, new TreeSet<>(Set.of("main", "test")), mainDeps, "UTF-8");
        assertThat(unitsWithoutMain.get(0).dependencies()).containsExactly(":core/main");
    }

    @Test
    void recordsSiblingReactorDepGavOnConsumerAndSkipsSelf() {
        var projectDeps = new TreeSet<String>();
        var reactorDeps = new TreeSet<String>();
        var variants = new TreeMap<String, ProjectVariant>();
        var externalArtifacts = new TreeSet<String>();

        MavenMetadataExtractor.recordSiblingReactorDep(
                ":consumer",
                ":jackson-databind",
                "com.fasterxml.jackson.core:jackson-databind:2.18.0",
                false,
                projectDeps,
                reactorDeps,
                variants,
                externalArtifacts);
        MavenMetadataExtractor.recordSiblingReactorDep(
                ":consumer",
                ":test-support",
                "org.example:test-support:1.0.0",
                true,
                projectDeps,
                reactorDeps,
                variants,
                externalArtifacts);

        assertThat(projectDeps).containsExactly(":jackson-databind", ":test-support");
        assertThat(reactorDeps).containsExactly(":jackson-databind/main", ":test-support/test");
        assertThat(variants.values())
                .containsExactly(
                        new ProjectVariant(":jackson-databind", "main"), new ProjectVariant(":test-support", "test"));
        assertThat(externalArtifacts)
                .containsExactly(
                        "com.fasterxml.jackson.core:jackson-databind:2.18.0", "org.example:test-support:1.0.0");

        // Self-dependency must be skipped completely (never record own GAV into externalArtifacts).
        var selfProjectDeps = new TreeSet<String>();
        var selfReactorDeps = new TreeSet<String>();
        var selfVariants = new TreeMap<String, ProjectVariant>();
        var selfExternalArtifacts = new TreeSet<String>();
        MavenMetadataExtractor.recordSiblingReactorDep(
                ":jackson-databind",
                ":jackson-databind",
                "com.fasterxml.jackson.core:jackson-databind:2.18.0",
                false,
                selfProjectDeps,
                selfReactorDeps,
                selfVariants,
                selfExternalArtifacts);
        assertThat(selfProjectDeps).isEmpty();
        assertThat(selfReactorDeps).isEmpty();
        assertThat(selfVariants).isEmpty();
        assertThat(selfExternalArtifacts).isEmpty();
    }

    @Test
    void buildsResourceOnlyMainUnit(@TempDir Path dir) {
        var resDir = dir.resolve("src/main/resources");
        var unit = MavenMetadataExtractor.buildResourceOnlyMainUnit(List.of(resDir), "UTF-8");
        assertThat(unit.sourceSet()).isEqualTo("main");
        assertThat(unit.resourceDirs()).containsExactly(resDir);
        assertThat(unit.encoding()).isEqualTo("UTF-8");
        assertThat(unit.javaDirs()).isEmpty();
        assertThat(unit.generatedDirs()).isEmpty();
        assertThat(unit.otherSourceDirs()).isEmpty();
        assertThat(unit.otherClassesDirs()).isEmpty();
        assertThat(unit.classpath()).isEmpty();
        assertThat(unit.annotationProcessorPath()).isEmpty();
        assertThat(unit.dependencies()).isEmpty();
        assertThat(unit.projectVariants()).isEmpty();
        assertThat(unit.externalArtifacts()).isEmpty();
        assertThat(unit.compilerArgs()).isEmpty();
        assertThat(unit.release()).isNull();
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
