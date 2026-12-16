package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MainAndGradleModelLoaderTest {
    @Nested
    class CliArgumentsAndExitCodes {
        @Test
        void helpAndVersionExitClean() {
            var help = Main.execute(new String[]{"--help"}, null);
            assertThat(help.exitCode()).isZero();
            assertThat(help.stdout()).contains("jakiri", "Usage:", "unwired-code", "Exit codes:");

            var version = Main.execute(new String[]{"--version"}, null);
            assertThat(version.exitCode()).isZero();
            assertThat(version.stdout().trim()).isEqualTo("jakiri " + Version.CURRENT);

            var empty = Main.execute(new String[]{}, null);
            assertThat(empty.exitCode()).isZero();
            assertThat(empty.stdout()).contains("Usage:");
        }

        @Test
        void rejectsInvalidFlagCombinationsAndUnknownFlags() {
            var badFlag = Main.execute(new String[]{"check", "--bogus"}, null);
            assertThat(badFlag.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(badFlag.stderr()).contains("unknown option");

            var bothBaselines = Main.execute(
                    new String[]{"check", "--baseline", "a.json", "--write-baseline", "b.json"},
                    null
            );
            assertThat(bothBaselines.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(bothBaselines.stderr()).contains("cannot combine");

            var dryOnCheck = Main.execute(new String[]{"check", "--dry-run"}, null);
            assertThat(dryOnCheck.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(dryOnCheck.stderr()).contains("only valid with `jakiri fix`");

            var writeBaselineOnFix = Main.execute(
                    new String[]{"fix", "--write-baseline", "b.json"}, null
            );
            assertThat(writeBaselineOnFix.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(writeBaselineOnFix.stderr()).contains("not valid with `jakiri fix`");
        }

        @Test
        void rejectsMavenOnlyProjectAndMissingBuild(@TempDir Path dir) throws IOException {
            var mavenDir = dir.resolve("maven-proj");
            Files.createDirectories(mavenDir);
            Files.writeString(mavenDir.resolve("pom.xml"), "<project/>");

            var mavenOutcome = Main.execute(new String[]{"check", mavenDir.toString()}, null);
            assertThat(mavenOutcome.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(mavenOutcome.stderr()).contains("Maven (pom.xml) builds are not supported");

            var emptyDir = dir.resolve("empty");
            Files.createDirectories(emptyDir);
            var emptyOutcome = Main.execute(new String[]{"check", emptyDir.toString()}, null);
            assertThat(emptyOutcome.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(emptyOutcome.stderr()).contains("no Gradle build found");
        }

        @Test
        void checkWriteBaselineAndCompileErrorThroughPrebuiltModel(@TempDir Path dir) throws IOException {
            Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n");
            var srcDir = dir.resolve("src/main/java/demo");
            Files.createDirectories(srcDir);
            Files.writeString(srcDir.resolve("Main.java"), """
                    package demo;
                    public class Main {
                        public static void main(String[] args) {}
                        static void dead() {}
                    }
                    """);

            var modelDir = dir.resolve("model");
            writeModelJson(modelDir, "root.json", ":", dir, srcDir.getParent().getParent(), "[]");

            // Check reports exit 1 with JSON output
            var check = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--format", "json"},
                    modelDir.toString()
            );
            assertThat(check.exitCode()).isEqualTo(Main.EXIT_FINDINGS);
            assertThat(check.stdout()).contains("\"unwired-code\"", "\"count\": 1");

            // --write-baseline records finding and exits 0; subsequent --baseline exits 0
            var baseline = dir.resolve("baseline.json");
            var write = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--write-baseline", baseline.toString()},
                    modelDir.toString()
            );
            assertThat(write.exitCode()).isEqualTo(Main.EXIT_CLEAN);
            assertThat(write.stderr()).contains("recorded 1 finding(s)");

            var withBaseline = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--baseline", baseline.toString()},
                    modelDir.toString()
            );
            assertThat(withBaseline.exitCode()).isEqualTo(Main.EXIT_CLEAN);
            assertThat(withBaseline.stdout()).contains("jakiri: no findings (1 baselined)");

            // Compiler error aborts with exit 2 (no partial results)
            Files.writeString(srcDir.resolve("Main.java"), "package demo; public class Main { int x = \"bad\"; }\n");
            var broken = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code"},
                    modelDir.toString()
            );
            assertThat(broken.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(broken.stderr()).contains("javac failed", "fix compiler errors");
        }
    }

    @Nested
    class ModelLoadingAndExcludes {
        @Test
        void rejectsStaleFormatVersionAndStaleJakiriVersion(@TempDir Path dir) throws IOException {
            var modelDir = dir.resolve("model");
            Files.createDirectories(modelDir);

            Files.writeString(modelDir.resolve("root.json"), """
                    {"formatVersion": 999, "jakiriVersion": "%s", "projectPath": ":", "buildDir": "%s", "units": []}
                    """.formatted(Version.CURRENT, dir.resolve("build")));
            assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("stale Gradle model format version");

            Files.writeString(modelDir.resolve("root.json"), """
                    {"formatVersion": 1, "jakiriVersion": "0.0.1-old", "projectPath": ":", "buildDir": "%s", "units": []}
                    """.formatted(dir.resolve("build")));
            assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("stale Gradle model written by jakiri 0.0.1-old");
        }

        @Test
        void excludedModuleMarksTransitiveDependenciesAsUsedByExcluded(@TempDir Path dir) throws IOException {
            var modelDir = dir.resolve("model");
            writeModelJson(modelDir, "core.json", ":core", dir.resolve("core"), dir.resolve("core/src"), "[]");
            writeModelJson(modelDir, "mid.json", ":mid", dir.resolve("mid"), dir.resolve("mid/src"), "[\":core/main\"]");
            writeModelJson(modelDir, "legacy.json", ":legacy", dir.resolve("legacy"), dir.resolve("legacy/src"), "[\":mid/main\"]");

            var model = GradleModelLoader.readModelDir(dir, modelDir, Set.of(":legacy"));

            assertThat(model.usedByExcluded()).containsExactlyInAnyOrder(":core", ":mid");
            assertThat(model.units()).extracting(u -> u.projectPath()).containsExactly(":core", ":mid");
        }

        @Test
        void modelCacheHitsUntilBuildFileMtimeOrClasspathChanges(@TempDir Path dir) throws IOException {
            var projDir = dir.resolve("proj");
            var srcDir = projDir.resolve("src/main/java/demo");
            Files.createDirectories(srcDir);
            Files.writeString(projDir.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n");
            var buildFile = projDir.resolve("build.gradle.kts");
            Files.writeString(buildFile, "plugins { java }\n");
            var javaFile = srcDir.resolve("App.java");
            Files.writeString(javaFile, "package demo; public class App {}\n");

            var extJar = dir.resolve("ext/lib.jar");
            Files.createDirectories(extJar.getParent());
            Files.writeString(extJar, "jar-bytes");
            var cpJson = "[\"" + extJar.toString().replace("\\", "\\\\") + "\"]";

            var producedDir = dir.resolve("produced");
            writeModelJson(producedDir, "root.json", ":", projDir, projDir.resolve("src/main/java"),
                    "[]", false, cpJson);

            var fp1 = GradleModelLoader.computeBuildFingerprint(projDir, Set.of());
            assertThat(fp1).isNotNull();

            var cacheDir = dir.resolve("cache");
            GradleModelLoader.saveCachedModel(producedDir, cacheDir, fp1);

            // Cache hit with identical build definition and existing classpath jar
            var hit = GradleModelLoader.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp1);
            assertThat(hit).isNotNull();
            assertThat(hit.units()).extracting(u -> u.unitId()).containsExactly(":/main");

            // End-to-end loadFromGradle serves from external cache without spawning Gradle
            var sysCacheRoot = dir.resolve("sys-cache");
            var prevProp = System.getProperty("jakiri.cacheDir");
            System.setProperty("jakiri.cacheDir", sysCacheRoot.toString());
            try {
                var resolvedCache = GradleModelLoader.resolveCacheDir(projDir);
                GradleModelLoader.saveCachedModel(producedDir, resolvedCache, fp1);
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
            Files.writeString(javaFile, "package demo; public class App { void ok() {} }\n");
            assertThat(GradleModelLoader.computeBuildFingerprint(projDir, Set.of())).isEqualTo(fp1);

            // Bumping build.gradle.kts mtime invalidates fingerprint and misses cache
            var origMtime = Files.getLastModifiedTime(buildFile).toMillis();
            Files.setLastModifiedTime(buildFile, FileTime.fromMillis(origMtime + 5_000L));
            var fp2 = GradleModelLoader.computeBuildFingerprint(projDir, Set.of());
            assertThat(fp2).isNotEqualTo(fp1);
            assertThat(GradleModelLoader.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp2)).isNull();

            // Restoring mtime but deleting a referenced classpath JAR misses cache
            Files.setLastModifiedTime(buildFile, FileTime.fromMillis(origMtime));
            assertThat(GradleModelLoader.computeBuildFingerprint(projDir, Set.of())).isEqualTo(fp1);
            Files.delete(extJar);
            assertThat(GradleModelLoader.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp1)).isNull();
        }

        @Test
        void hasSourceGenTaskDepsBypassesModelCache(@TempDir Path dir) throws IOException {
            var projDir = dir.resolve("proj");
            Files.createDirectories(projDir);
            Files.writeString(projDir.resolve("settings.gradle.kts"), "rootProject.name = \"gen\"\n");
            Files.writeString(projDir.resolve("build.gradle.kts"), "plugins { java }\n");

            var producedDir = dir.resolve("produced");
            writeModelJson(producedDir, "root.json", ":", projDir, projDir.resolve("src/main/java"),
                    "[]", false, "[]");
            writeModelJson(producedDir, "codegen.json", ":codegen", projDir.resolve("codegen"),
                    projDir.resolve("codegen/src/main/java"), "[]", true, "[]");

            var fp = GradleModelLoader.computeBuildFingerprint(projDir, Set.of());
            assertThat(fp).isNotNull();

            var cacheDir = dir.resolve("cache");
            GradleModelLoader.saveCachedModel(producedDir, cacheDir, fp);

            assertThat(GradleModelLoader.tryLoadCachedModel(projDir, Set.of(), cacheDir, fp)).isNull();
        }
    }

    private static void writeModelJson(
            Path modelDir,
            String fileName,
            String projectPath,
            Path projectDir,
            Path javaDir,
            String depsJson
    ) throws IOException {
        writeModelJson(modelDir, fileName, projectPath, projectDir, javaDir, depsJson, false, "[]");
    }

    private static void writeModelJson(
            Path modelDir,
            String fileName,
            String projectPath,
            Path projectDir,
            Path javaDir,
            String depsJson,
            boolean hasSourceGenTaskDeps,
            String classpathJson
    ) throws IOException {
        Files.createDirectories(modelDir);
        Files.writeString(modelDir.resolve(fileName), """
                {
                  "formatVersion": 1,
                  "jakiriVersion": "%s",
                  "projectPath": "%s",
                  "buildDir": "%s",
                  "isLibrary": false,
                  "hasSourceGenTaskDeps": %s,
                  "mainClasses": [],
                  "manifestClasses": [],
                  "artifacts": {},
                  "units": [
                    {
                      "sourceSet": "main",
                      "javaDirs": ["%s"],
                      "generatedDirs": [],
                      "otherSourceDirs": [],
                      "resourceDirs": [],
                      "classpath": %s,
                      "directClasspath": [],
                      "annotationProcessorPath": [],
                      "dependencies": %s,
                      "projectVariants": [],
                      "release": 21,
                      "sourceCompatibility": "21",
                      "targetCompatibility": "21",
                      "encoding": "UTF-8",
                      "compilerArgs": []
                    }
                  ]
                }
                """.formatted(
                Version.CURRENT, projectPath,
                projectDir.resolve("build").toString().replace("\\", "\\\\"),
                hasSourceGenTaskDeps,
                javaDir.toString().replace("\\", "\\\\"),
                classpathJson,
                depsJson
        ));
    }
}
