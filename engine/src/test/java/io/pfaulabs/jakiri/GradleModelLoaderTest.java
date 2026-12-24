package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.copyGradleWrapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class GradleModelLoaderTest {
    @Test
    void rejectsStaleFormatVersionAndStaleJakiriVersion(@TempDir Path dir) throws IOException {
        var modelDir = dir.resolve("model");
        Files.createDirectories(modelDir);
        var buildDir = dir.resolve("build").toString().replace("\\", "\\\\");

        Files.writeString(modelDir.resolve("root.json"), """
                {"formatVersion": 999, "jakiriVersion": "%s", "projectPath": ":", "buildDir": "%s", "units": []}
                """.formatted(Version.CURRENT, buildDir));
        assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("stale Gradle model format version");

        Files.writeString(modelDir.resolve("root.json"), """
                {"formatVersion": 2, "jakiriVersion": "0.0.1-old", "projectPath": ":", "buildDir": "%s", "units": []}
                """.formatted(buildDir));
        assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("stale Gradle model written by jakiri 0.0.1-old");
    }

    @Test
    void excludedModuleMarksTransitiveDependenciesAsUsedByExcluded(@TempDir Path dir) throws IOException {
        var modelDir = dir.resolve("model");
        TestModels.writeModelJson(modelDir, "core.json", ":core", dir.resolve("core"), dir.resolve("core/src"), "[]");
        TestModels.writeModelJson(
                modelDir, "mid.json", ":mid", dir.resolve("mid"), dir.resolve("mid/src"), "[\":core/main\"]");
        TestModels.writeModelJson(
                modelDir,
                "legacy.json",
                ":legacy",
                dir.resolve("legacy"),
                dir.resolve("legacy/src"),
                "[\":mid/main\"]");

        var model = GradleModelLoader.readModelDir(dir, modelDir, Set.of(":legacy"));

        assertThat(model.usedByExcluded()).containsExactlyInAnyOrder(":core", ":mid");
        assertThat(model.units()).extracting(u -> u.projectPath()).containsExactly(":core", ":mid");
    }

    @Test
    void publicApiOfProjectsThatPublishedOnesExposeIsPublished(@TempDir Path dir) throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "exposed"
                include(":sdk", ":model", ":types", ":internal", ":ivy")
                """);
        writeJavaSubproject(dir, "sdk", "`java-library`; `maven-publish`", """
                dependencies {
                    api(project(":model"))
                    implementation(project(":internal"))
                }
                """, null);
        writeJavaSubproject(dir, "model", "`java-library`", "dependencies { compileOnly(project(\":types\")) }", null);
        writeJavaSubproject(dir, "types", "`java-library`", "", null);
        writeJavaSubproject(dir, "internal", "`java-library`", "", null);
        writeJavaSubproject(dir, "ivy", "`java-library`; `ivy-publish`", "", null);

        var model = GradleModelLoader.loadFromGradle(dir, Set.of());

        assertThat(model.units())
                .filteredOn(u -> u.sourceSet().equals("main") && u.isLibrary())
                .extracting(u -> u.projectPath())
                .containsExactlyInAnyOrder(":sdk", ":model", ":types", ":ivy");
    }

    @Test
    void marksBenchmarkAndHarnessSourceSetsAsTest(@TempDir Path dir) throws IOException {
        var modelDir = dir.resolve("model");
        Files.createDirectories(modelDir);
        var buildDir = dir.resolve("build").toString().replace("\\", "\\\\");
        var srcDir = dir.resolve("src").toString().replace("\\", "\\\\");
        var sourceSets = List.of(
                "main",
                "benchmarkSupport",
                "test",
                "integrationTest",
                "jmh",
                "customJmh",
                "jcstress",
                "benchmark",
                "benchmarks",
                "gatling",
                "fuzz");
        var unitsJson = new StringBuilder("[");
        for (var i = 0; i < sourceSets.size(); i++) {
            if (i > 0) {
                unitsJson.append(",");
            }
            unitsJson.append("""
                    {
                      "sourceSet": "%s",
                      "javaDirs": ["%s"],
                      "generatedDirs": [],
                      "otherSourceDirs": [],
                      "resourceDirs": [],
                      "classpath": [],
                      "directClasspath": [],
                      "annotationProcessorPath": [],
                      "dependencies": [],
                      "projectVariants": [],
                      "release": 21,
                      "sourceCompatibility": "21",
                      "targetCompatibility": "21",
                      "encoding": "UTF-8",
                      "compilerArgs": []
                    }
                    """.formatted(sourceSets.get(i), srcDir));
        }
        unitsJson.append("]");
        Files.writeString(modelDir.resolve("root.json"), """
                {
                  "formatVersion": 2,
                  "jakiriVersion": "%s",
                  "projectPath": ":",
                  "buildDir": "%s",
                  "isLibrary": false,
                  "hasSourceGenTaskDeps": false,
                  "mainClasses": [],
                  "manifestClasses": [],
                  "artifacts": {},
                  "units": %s
                }
                """.formatted(Version.CURRENT, buildDir, unitsJson));

        var model = GradleModelLoader.readModelDir(dir, modelDir, Set.of());
        var testSets = model.units().stream()
                .filter(u -> u.isTest())
                .map(u -> u.sourceSet())
                .toList();
        var prodSets = model.units().stream()
                .filter(u -> !u.isTest())
                .map(u -> u.sourceSet())
                .toList();

        assertThat(testSets)
                .containsExactlyInAnyOrder(
                        "test",
                        "integrationTest",
                        "jmh",
                        "customJmh",
                        "jcstress",
                        "benchmark",
                        "benchmarks",
                        "gatling",
                        "fuzz");
        assertThat(prodSets).containsExactlyInAnyOrder("main", "benchmarkSupport");
    }

    @Test
    void modelCacheHitsUntilBuildFileMtimeOrClasspathChanges(@TempDir Path dir) throws IOException {
        var projDir = dir.resolve("proj");
        Files.createDirectories(projDir);
        Files.writeString(projDir.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n");
        var buildFile = projDir.resolve("build.gradle.kts");
        Files.writeString(buildFile, "plugins { java }\n");
        TestModels.copyFixture("gradle-model/model-cache/initial/App.java", projDir.resolve("src/main/java"));
        var javaFile = projDir.resolve("src/main/java/demo/App.java");

        var extJar = dir.resolve("ext/lib.jar");
        Files.createDirectories(extJar.getParent());
        Files.writeString(extJar, "jar-bytes");
        var cpJson = "[\"" + extJar.toString().replace("\\", "\\\\") + "\"]";

        var producedDir = dir.resolve("produced");
        TestModels.writeModelJson(
                producedDir, "root.json", ":", projDir, projDir.resolve("src/main/java"), "[]", false, cpJson, "[]");

        var initHash = GradleModelLoader.initScriptShortHash();
        var fp1 = GradleModelCache.computeBuildFingerprint(projDir, Set.of(), initHash);
        assertThat(fp1).isNotNull();

        // End-to-end loadFromGradle serves from external cache without spawning Gradle
        var sysCacheRoot = dir.resolve("sys-cache");
        var prevProp = System.getProperty("jakiri.cacheDir");
        System.setProperty("jakiri.cacheDir", sysCacheRoot.toString());
        Path cacheDir;
        try {
            cacheDir = GradleModelCache.resolveCacheDir(projDir);
            GradleModelCache.saveCachedModel(producedDir, cacheDir, fp1);
            var loaded = GradleModelLoader.loadFromGradle(projDir, Set.of());
            assertThat(loaded.units()).extracting(u -> u.unitId()).containsExactly(":/main");
        } finally {
            if (prevProp == null) {
                System.clearProperty("jakiri.cacheDir");
            } else {
                System.setProperty("jakiri.cacheDir", prevProp);
            }
        }

        // Editing a regular Java source file does not invalidate the build fingerprint
        Files.writeString(javaFile, TestModels.readFixture("gradle-model/model-cache/modified/App.java"));
        assertThat(GradleModelCache.computeBuildFingerprint(projDir, Set.of(), initHash))
                .isEqualTo(fp1);

        // Bumping build.gradle.kts mtime invalidates fingerprint and misses cache
        var origMtime = Files.getLastModifiedTime(buildFile).toMillis();
        Files.setLastModifiedTime(buildFile, FileTime.fromMillis(origMtime + 5_000L));
        var fp2 = GradleModelCache.computeBuildFingerprint(projDir, Set.of(), initHash);
        assertThat(fp2).isNotNull().isNotEqualTo(fp1);
        assertThat(GradleModelCache.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp2))
                .isNull();

        // Restoring mtime but deleting a referenced classpath JAR misses cache
        Files.setLastModifiedTime(buildFile, FileTime.fromMillis(origMtime));
        assertThat(GradleModelCache.computeBuildFingerprint(projDir, Set.of(), initHash))
                .isEqualTo(fp1);
        Files.delete(extJar);
        assertThat(GradleModelCache.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp1))
                .isNull();
    }

    @Test
    void hasSourceGenTaskDepsBypassesModelCache(@TempDir Path dir) throws IOException {
        var projDir = dir.resolve("proj");
        Files.createDirectories(projDir);
        Files.writeString(projDir.resolve("settings.gradle.kts"), "rootProject.name = \"gen\"\n");
        Files.writeString(projDir.resolve("build.gradle.kts"), "plugins { java }\n");

        var producedDir = dir.resolve("produced");
        TestModels.writeModelJson(producedDir, "root.json", ":", projDir, projDir.resolve("src/main/java"), "[]");
        TestModels.writeModelJson(
                producedDir,
                "codegen.json",
                ":codegen",
                projDir.resolve("codegen"),
                projDir.resolve("codegen/src/main/java"),
                "[]",
                true,
                "[]",
                "[]");

        var fp = GradleModelCache.computeBuildFingerprint(projDir, Set.of(), GradleModelLoader.initScriptShortHash());
        assertThat(fp).isNotNull();

        var cacheDir = dir.resolve("cache");
        GradleModelCache.saveCachedModel(producedDir, cacheDir, fp);

        assertThat(GradleModelCache.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp))
                .isNull();
    }

    @Test
    void skipsUnresolvableTestClasspathForEmptyTestSourceSetAndSupportsExclude(@TempDir Path dir) throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "issue39"
                include(":app", ":extra")
                """);

        writeJavaSubproject(dir, "app", "java", "", "gradle-model/issue39-empty-test/app/Main.java");
        writeJavaSubproject(dir, "extra", "java", """
                dependencies {
                    testImplementation("com.fasterxml.jackson.core:jackson-core")
                }
                """, "gradle-model/issue39-empty-test/extra/Helper.java");

        // Without --exclude: :extra has no test sources, so :extra:testCompileClasspath is never resolved
        var model = GradleModelLoader.loadFromGradle(dir, Set.of());
        assertThat(model.units()).extracting(u -> u.unitId()).contains(":app/main", ":extra/main", ":extra/test");
        var extraTest = model.units().stream()
                .filter(u -> u.unitId().equals(":extra/test"))
                .findFirst()
                .orElseThrow();
        assertThat(extraTest.classpath()).isEmpty();

        var checkAll = EngineRunner.execute(checkRequest(dir, List.of()), false, false);
        assertThat(checkAll.exitCode()).as("stderr: %s", checkAll.stderr()).isZero();
    }

    @Test
    void excludeSkipsModuleWithUnresolvableCompileClasspathAndPreservesUsedByExcluded(@TempDir Path dir)
            throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "issue39-broken-excluded"
                include(":app", ":core", ":extra")
                """);

        writeJavaSubproject(dir, "core", "`java-library`", "", "gradle-model/issue39-excluded/core/Shared.java");
        writeJavaSubproject(dir, "app", "java", "", "gradle-model/issue39-excluded/app/Main.java");
        writeJavaSubproject(dir, "extra", "java", """
                dependencies {
                    implementation(project(":core"))
                    implementation("com.fasterxml.jackson.core:jackson-core")
                }
                """, "gradle-model/issue39-excluded/extra/Broken.java");

        // Sanity check: without --exclude, :extra's broken compileClasspath fails model extraction
        assertThatThrownBy(() -> GradleModelLoader.loadFromGradle(dir, Set.of()))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("Gradle model task failed");

        // With --exclude :extra: :extra's configurations are never resolved, and :core stays marked usedByExcluded
        var model = GradleModelLoader.loadFromGradle(dir, Set.of(":extra"));
        assertThat(model.units()).extracting(u -> u.projectPath()).containsOnly(":app", ":core");
        assertThat(model.usedByExcluded()).containsExactly(":core");

        var checkExcluded = EngineRunner.execute(checkRequest(dir, List.of(":extra")), false, false);
        assertThat(checkExcluded.exitCode())
                .as("stderr: %s", checkExcluded.stderr())
                .isZero();
    }

    @Test
    void generatedSourcesInPreviouslyEmptySourceSetStillResolveClasspath(@TempDir Path dir) throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "issue39-codegen"
                include(":lib", ":app")
                """);

        writeJavaSubproject(dir, "lib", "`java-library`", "", "gradle-model/issue39-codegen/lib/Lib.java");
        writeJavaSubproject(dir, "app", "java", """
                dependencies {
                    implementation(project(":lib"))
                }
                val genOut = layout.buildDirectory.dir("generated/sources/demo/java")
                val genSources = tasks.register("genSources") {
                    outputs.dir(genOut)
                    doLast {
                        val f = genOut.get().file("app/GeneratedMain.java").asFile
                        f.parentFile.mkdirs()
                        f.writeText("package app; public class GeneratedMain { public static void main(String[] args) { System.out.println(lib.Lib.value()); } }\\n")
                    }
                }
                sourceSets.named("main") {
                    java.srcDir(genSources)
                }
                """, null);

        var model = GradleModelLoader.loadFromGradle(dir, Set.of());
        var appMain = model.units().stream()
                .filter(u -> u.unitId().equals(":app/main"))
                .findFirst()
                .orElseThrow();
        assertThat(appMain.dependencies()).contains(":lib/main");
        assertThat(appMain.generatedDirs()).isNotEmpty();

        var check = EngineRunner.execute(checkRequest(dir, List.of()), false, false);
        assertThat(check.exitCode()).as("stderr: %s", check.stderr()).isZero();
    }

    @Test
    void buildsTaskProducedCompileClasspathFilesBeforeModelExtraction(@TempDir Path dir) throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "issue49"
                """);
        Files.writeString(dir.resolve("build.gradle.kts"), """
                plugins {
                    application
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                val vendor = sourceSets.create("vendor")
                val vendorJar = tasks.register<Jar>("vendorJar") {
                    archiveFileName.set("vendor.jar")
                    destinationDirectory.set(layout.projectDirectory.dir(".gradle/vendor-cache"))
                    from(vendor.output)
                }
                dependencies {
                    compileOnly(files(vendorJar))
                    runtimeOnly(files(vendorJar))
                }
                application {
                    mainClass.set("demo.app.Main")
                }
                """);
        TestModels.copyFixture("gradle-model/issue49/main", dir.resolve("src/main/java"));
        TestModels.copyFixture("gradle-model/issue49/vendor", dir.resolve("src/vendor/java"));

        var vendorJarPath = dir.resolve(".gradle/vendor-cache/vendor.jar");
        assertThat(vendorJarPath).doesNotExist();

        var check = EngineRunner.execute(checkRequest(dir, List.of(), List.of()), false, false);
        assertThat(vendorJarPath).isRegularFile();
        assertThat(check.exitCode())
                .as("stdout: %s\nstderr: %s", check.stdout(), check.stderr())
                .isZero();
        assertThat(check.stdout()).contains("jakiri: no findings");
    }

    @Test
    void kotlinDefaultLayoutKeepsOtherSourceDirsExcludesJavaClassesAndSkipsEmptyTest(@TempDir Path dir)
            throws IOException {
        copyGradleWrapper(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "issue43-kotlin-layout"
                """);
        // Simulate Kotlin Gradle plugin's default sourceSet layout offline: kotlin.srcDirs includes
        // src/main/java + src/main/kotlin (and src/test/java + src/test/kotlin), while classesDirs
        // includes build/classes/kotlin/main alongside build/classes/java/main.
        Files.writeString(dir.resolve("build.gradle.kts"), """
                plugins {
                    application
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                application {
                    mainClass.set("demo.Main")
                }
                sourceSets.named("main") {
                    val kt = objects.sourceDirectorySet("kotlin", "Kotlin source")
                    kt.srcDirs("src/main/java", "src/main/kotlin")
                    extensions.add("kotlin", kt)
                    (output.classesDirs as ConfigurableFileCollection).from(
                        layout.buildDirectory.dir("classes/kotlin/main")
                    )
                }
                sourceSets.named("test") {
                    val kt = objects.sourceDirectorySet("kotlin", "Kotlin test source")
                    kt.srcDirs("src/test/java", "src/test/kotlin")
                    extensions.add("kotlin", kt)
                }
                dependencies {
                    testImplementation("com.fasterxml.jackson.core:jackson-core")
                }
                """);
        TestModels.copyFixture("gradle-model/issue43-kotlin-layout", dir.resolve("src/main/java"));

        var model = GradleModelLoader.loadFromGradle(dir, Set.of());
        var mainUnit = model.units().stream()
                .filter(u -> u.unitId().equals(":/main"))
                .findFirst()
                .orElseThrow();
        var canonicalMainJava = dir.resolve("src/main/java").toRealPath();
        var canonicalMainKotlin = dir.toRealPath().resolve("src/main/kotlin");
        assertThat(mainUnit.javaDirs()).containsExactly(canonicalMainJava);
        assertThat(mainUnit.otherSourceDirs()).containsExactlyInAnyOrder(canonicalMainJava, canonicalMainKotlin);
        assertThat(mainUnit.generatedDirs()).isEmpty();
        assertThat(mainUnit.otherClassesDirs())
                .anySatisfy(p -> assertThat(p.toString().replace('\\', '/')).endsWith("/classes/kotlin/main"))
                .noneSatisfy(p -> assertThat(p.toString().replace('\\', '/')).contains("/classes/java/"));

        var testUnit = model.units().stream()
                .filter(u -> u.unitId().equals(":/test"))
                .findFirst()
                .orElseThrow();
        assertThat(testUnit.classpath()).isEmpty();

        // Issue #43: Java files under src/main/java must not count as Kotlin references to themselves.
        var check = EngineRunner.execute(checkRequest(dir, List.of(), List.of()), false, false);
        assertThat(check.exitCode())
                .as("stdout: %s\nstderr: %s", check.stdout(), check.stderr())
                .isEqualTo(1);
        assertThat(check.stdout())
                .contains("unwired-code", "demo.Leftover", "demo.util.Labels.shout")
                .contains("overwide-visibility", "demo.util.Labels.trim");
    }

    private static void writeJavaSubproject(
            Path root, String name, String plugin, String extraBuildKts, @Nullable String fixturePath)
            throws IOException {
        var sub = root.resolve(name);
        Files.createDirectories(sub);
        Files.writeString(sub.resolve("build.gradle.kts"), """
                plugins {
                    %s
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                %s
                """.formatted(plugin, extraBuildKts));
        if (fixturePath != null) {
            TestModels.copyFixture(fixturePath, sub.resolve("src/main/java"));
        }
    }

    private static Request checkRequest(Path projectRoot, List<String> exclude) {
        return checkRequest(projectRoot, exclude, List.of("unwired-code"));
    }

    private static Request checkRequest(Path projectRoot, List<String> exclude, List<String> only) {
        return Request.builder()
                .projectRoot(projectRoot.toString())
                .only(only)
                .exclude(exclude)
                .build();
    }
}
