package io.pfaulabs.jakiri.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.Version;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MainTest {
    @Test
    void helpAndVersionExitClean() {
        var help = Main.execute(new String[] {"--help"}, null);
        assertThat(help.exitCode()).isZero();
        assertThat(help.stdout()).contains("jakiri", "Usage:", "unwired-code", "Exit codes:");

        var version = Main.execute(new String[] {"--version"}, null);
        assertThat(version.exitCode()).isZero();
        assertThat(version.stdout().trim()).isEqualTo("jakiri " + Version.CURRENT);

        var empty = Main.execute(new String[] {}, null);
        assertThat(empty.exitCode()).isZero();
        assertThat(empty.stdout()).contains("Usage:");
    }

    @Test
    void rejectsInvalidFlagCombinationsAndUnknownFlags() {
        var badFlag = Main.execute(new String[] {"check", "--bogus"}, null);
        assertThat(badFlag.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(badFlag.stderr()).contains("unknown option");

        var bothBaselines =
                Main.execute(new String[] {"check", "--baseline", "a.json", "--write-baseline", "b.json"}, null);
        assertThat(bothBaselines.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(bothBaselines.stderr()).contains("cannot combine");

        var dryOnCheck = Main.execute(new String[] {"check", "--dry-run"}, null);
        assertThat(dryOnCheck.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(dryOnCheck.stderr()).contains("only valid with `jakiri fix`");

        var writeBaselineOnFix = Main.execute(new String[] {"fix", "--write-baseline", "b.json"}, null);
        assertThat(writeBaselineOnFix.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(writeBaselineOnFix.stderr()).contains("not valid with `jakiri fix`");

        var badFormatOnFix = Main.execute(new String[] {"fix", "--format=bogus"}, null);
        assertThat(badFormatOnFix.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(badFormatOnFix.stderr()).contains("unknown format");

        var jsonFormatOnFix = Main.execute(new String[] {"fix", "--format=json"}, null);
        assertThat(jsonFormatOnFix.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(jsonFormatOnFix.stderr()).contains("not supported with `jakiri fix`");
    }

    @Test
    void rejectsMavenOnlyProjectAndMissingBuild(@TempDir Path dir) throws IOException {
        var mavenDir = dir.resolve("maven-proj");
        var mavenSub = mavenDir.resolve("sub");
        Files.createDirectories(mavenSub);
        Files.writeString(mavenDir.resolve("pom.xml"), "<project/>");

        var mavenOutcome = Main.execute(new String[] {"check", mavenSub.toString()}, null);
        assertThat(mavenOutcome.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(mavenOutcome.stderr())
                .contains("Maven (pom.xml) builds", "jakiri-maven-plugin", "jakiri-maven4-plugin");

        var emptyDir = dir.resolve("empty");
        Files.createDirectories(emptyDir);
        var emptyOutcome = Main.execute(new String[] {"check", emptyDir.toString()}, null);
        assertThat(emptyOutcome.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(emptyOutcome.stderr()).contains("no Gradle build found");
    }

    @Test
    void checkWriteBaselineAndCompileErrorThroughPrebuiltModel(@TempDir Path dir) throws IOException {
        copyFixture("prebuilt-model", dir);

        var modelDir = dir.resolve("model");
        writeMinimalModelJson(modelDir, dir, dir.resolve("src/main/java"));

        // Check reports exit 1 with JSON output
        var check = Main.execute(
                new String[] {"check", dir.toString(), "--only", "unwired-code", "--format", "json"},
                modelDir.toString());
        assertThat(check.exitCode()).isEqualTo(Main.EXIT_FINDINGS);
        assertThat(check.stdout()).contains("\"unwired-code\"", "\"count\": 1");

        // --write-baseline records finding and exits 0; subsequent --baseline exits 0
        var baseline = dir.resolve("baseline.json");
        var write = Main.execute(
                new String[] {"check", dir.toString(), "--only", "unwired-code", "--write-baseline", baseline.toString()
                },
                modelDir.toString());
        assertThat(write.exitCode()).isEqualTo(Main.EXIT_CLEAN);
        assertThat(write.stderr()).contains("recorded 1 finding(s)");

        var withBaseline = Main.execute(
                new String[] {"check", dir.toString(), "--only", "unwired-code", "--baseline", baseline.toString()},
                modelDir.toString());
        assertThat(withBaseline.exitCode()).isEqualTo(Main.EXIT_CLEAN);
        assertThat(withBaseline.stdout()).contains("jakiri: no findings (1 baselined)");

        // --timings writes per-phase timings to stderr without polluting JSON stdout
        var checkTimings = Main.execute(
                new String[] {"check", dir.toString(), "--only", "unwired-code", "--format", "json", "--timings"},
                modelDir.toString());
        assertThat(checkTimings.exitCode()).isEqualTo(Main.EXIT_FINDINGS);
        assertThat(checkTimings.stdout()).startsWith("{");
        assertThat(checkTimings.stderr())
                .contains("jakiri timings:", "model=", "extract=", "analyze=", "render=", "total=");

        var fixTimings = Main.execute(
                new String[] {"fix", dir.toString(), "--only", "unwired-code", "--dry-run", "--allow-dirty", "--timings"
                },
                modelDir.toString());
        assertThat(fixTimings.exitCode()).isEqualTo(Main.EXIT_CLEAN);
        assertThat(fixTimings.stderr())
                .contains("jakiri timings:", "verify=", "compiles=", "units=", "files=", "reextract=");

        // Compiler error aborts with exit 2 (no partial results)
        copyFixture("prebuilt-model-broken", dir);
        var broken =
                Main.execute(new String[] {"check", dir.toString(), "--only", "unwired-code"}, modelDir.toString());
        assertThat(broken.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(broken.stderr()).contains("javac failed", "fix compiler errors");
    }

    private static void copyFixture(String fixturePath, Path targetDir) throws IOException {
        var resource = "/fixtures/" + fixturePath;
        var url = Objects.requireNonNull(MainTest.class.getResource(resource), "Missing fixture: " + resource);
        Path sourceDir;
        try {
            sourceDir = Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Invalid fixture URI: " + url, e);
        }
        Files.createDirectories(targetDir);
        try (var walk = Files.walk(sourceDir)) {
            for (var file : walk.filter(Files::isRegularFile).sorted().toList()) {
                var dest = targetDir.resolve(sourceDir.relativize(file));
                var parent = dest.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void writeMinimalModelJson(Path modelDir, Path projectDir, Path srcDir) throws IOException {
        Files.createDirectories(modelDir);
        var escProj = projectDir.resolve("build").toString().replace("\\", "\\\\");
        var escSrc = srcDir.toString().replace("\\", "\\\\");
        Files.writeString(modelDir.resolve("root.json"), """
                {
                  "formatVersion": 2,
                  "jakiriVersion": "%s",
                  "projectPath": ":",
                  "buildDir": "%s",
                  "published": false,
                  "mainClasses": [],
                  "manifestClasses": [],
                  "units": [
                    {
                      "unitId": ":/main",
                      "sourceSet": "main",
                      "isTest": false,
                      "javaDirs": ["%s"],
                      "generatedDirs": [],
                      "resourceDirs": [],
                      "otherSourceDirs": [],
                      "otherClassesDirs": [],
                      "classpath": [],
                      "annotationProcessorPath": [],
                      "externalArtifacts": [],
                      "compilerArgs": [],
                      "dependsOnUnits": [],
                      "release": 21,
                      "source": "21",
                      "target": "21",
                      "encoding": "UTF-8"
                    }
                  ]
                }
                """.formatted(Version.CURRENT, escProj, escSrc));
    }
}
