package io.github.onemorelint.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MainAndGradleModelLoaderTest {
    @Nested
    class CliArgumentsAndExitCodes {
        @Test
        void helpAndVersionExitClean() {
            var help = Main.execute(new String[]{"--help"}, null, null, false);
            assertThat(help.exitCode()).isZero();
            assertThat(help.stdout()).contains("jakiri", "Usage:", "unwired-code", "Exit codes:");

            var version = Main.execute(new String[]{"--version"}, null, null, false);
            assertThat(version.exitCode()).isZero();
            assertThat(version.stdout().trim()).isEqualTo("jakiri " + Version.CURRENT);

            var empty = Main.execute(new String[]{}, null, null, false);
            assertThat(empty.exitCode()).isZero();
            assertThat(empty.stdout()).contains("Usage:");
        }

        @Test
        void rejectsInvalidFlagCombinationsAndUnknownFlags() {
            var badFlag = Main.execute(new String[]{"check", "--bogus"}, null, null, false);
            assertThat(badFlag.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(badFlag.stderr()).contains("unknown option");

            var bothBaselines = Main.execute(
                    new String[]{"check", "--baseline", "a.json", "--write-baseline", "b.json"},
                    null, null, false
            );
            assertThat(bothBaselines.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(bothBaselines.stderr()).contains("cannot combine");

            var dryOnCheck = Main.execute(new String[]{"check", "--dry-run"}, null, null, false);
            assertThat(dryOnCheck.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(dryOnCheck.stderr()).contains("only valid with `jakiri fix`");

            var writeBaselineOnFix = Main.execute(
                    new String[]{"fix", "--write-baseline", "b.json"}, null, null, false
            );
            assertThat(writeBaselineOnFix.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(writeBaselineOnFix.stderr()).contains("not valid with `jakiri fix`");
        }

        @Test
        void rejectsMavenOnlyProjectAndMissingBuild(@TempDir Path dir) throws IOException {
            var mavenDir = dir.resolve("maven-proj");
            Files.createDirectories(mavenDir);
            Files.writeString(mavenDir.resolve("pom.xml"), "<project/>");

            var mavenOutcome = Main.execute(new String[]{"check", mavenDir.toString()}, null, null, false);
            assertThat(mavenOutcome.exitCode()).isEqualTo(Main.EXIT_ERROR);
            assertThat(mavenOutcome.stderr()).contains("Maven (pom.xml) builds are not supported");

            var emptyDir = dir.resolve("empty");
            Files.createDirectories(emptyDir);
            var emptyOutcome = Main.execute(new String[]{"check", emptyDir.toString()}, null, null, false);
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
            writeModelJson(modelDir, "root.json", ":", dir, false, srcDir.getParent().getParent(), "[]");

            // Check reports exit 1 with JSON output
            var check = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--format", "json"},
                    modelDir.toString(), null, false
            );
            assertThat(check.exitCode()).isEqualTo(Main.EXIT_FINDINGS);
            assertThat(check.stdout()).contains("\"unwired-code\"", "\"count\": 1");

            // --write-baseline records finding and exits 0; subsequent --baseline exits 0
            var baseline = dir.resolve("baseline.json");
            var write = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--write-baseline", baseline.toString()},
                    modelDir.toString(), null, false
            );
            assertThat(write.exitCode()).isEqualTo(Main.EXIT_CLEAN);
            assertThat(write.stderr()).contains("recorded 1 finding(s)");

            var withBaseline = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code", "--baseline", baseline.toString()},
                    modelDir.toString(), null, false
            );
            assertThat(withBaseline.exitCode()).isEqualTo(Main.EXIT_CLEAN);
            assertThat(withBaseline.stdout()).contains("jakiri: no findings (1 baselined)");

            // Compiler error aborts with exit 2 (no partial results)
            Files.writeString(srcDir.resolve("Main.java"), "package demo; public class Main { int x = \"bad\"; }\n");
            var broken = Main.execute(
                    new String[]{"check", dir.toString(), "--only", "unwired-code"},
                    modelDir.toString(), null, false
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
                    {"formatVersion": 999, "jakiriVersion": "%s", "projectPath": ":", "projectDir": "%s", "buildDir": "%s", "units": []}
                    """.formatted(Version.CURRENT, dir, dir.resolve("build")));
            assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("stale Gradle model format version");

            Files.writeString(modelDir.resolve("root.json"), """
                    {"formatVersion": 1, "jakiriVersion": "0.0.1-old", "projectPath": ":", "projectDir": "%s", "buildDir": "%s", "units": []}
                    """.formatted(dir, dir.resolve("build")));
            assertThatThrownBy(() -> GradleModelLoader.readModelDir(dir, modelDir, Set.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("stale Gradle model written by jakiri 0.0.1-old");
        }

        @Test
        void excludedModuleMarksTransitiveDependenciesAsUsedByExcluded(@TempDir Path dir) throws IOException {
            var modelDir = dir.resolve("model");
            writeModelJson(modelDir, "core.json", ":core", dir.resolve("core"), false, dir.resolve("core/src"), "[]");
            writeModelJson(modelDir, "mid.json", ":mid", dir.resolve("mid"), false, dir.resolve("mid/src"), "[\":core/main\"]");
            writeModelJson(modelDir, "legacy.json", ":legacy", dir.resolve("legacy"), false, dir.resolve("legacy/src"), "[\":mid/main\"]");

            var model = GradleModelLoader.readModelDir(dir, modelDir, Set.of(":legacy"));

            assertThat(model.excludedProjects()).containsExactly(":legacy");
            assertThat(model.usedByExcluded()).containsExactlyInAnyOrder(":core", ":mid");
            assertThat(model.units()).extracting(u -> u.projectPath()).containsExactly(":core", ":mid");
        }
    }

    private static void writeModelJson(
            Path modelDir,
            String fileName,
            String projectPath,
            Path projectDir,
            boolean isLibrary,
            Path javaDir,
            String depsJson
    ) throws IOException {
        Files.createDirectories(modelDir);
        Files.writeString(modelDir.resolve(fileName), """
                {
                  "formatVersion": 1,
                  "jakiriVersion": "%s",
                  "projectPath": "%s",
                  "projectDir": "%s",
                  "buildDir": "%s",
                  "isLibrary": %s,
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
                      "classpath": [],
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
                projectDir.toString().replace("\\", "\\\\"),
                projectDir.resolve("build").toString().replace("\\", "\\\\"),
                isLibrary,
                javaDir.toString().replace("\\", "\\\\"),
                depsJson
        ));
    }
}
