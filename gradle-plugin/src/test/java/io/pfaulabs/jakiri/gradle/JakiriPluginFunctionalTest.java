package io.pfaulabs.jakiri.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JakiriPluginFunctionalTest {
    private static final String[] CHECK_ARGS = {
        "jakiriCheck", "--offline", "--configuration-cache", "-Dorg.gradle.isolated-projects=true", "--stacktrace"
    };

    @Test
    void jakiriCheckAndFixWorkOfflineWithConfigurationCacheAndIsolatedProjects(@TempDir Path projectDir)
            throws IOException {
        copyFixture("check-and-fix", projectDir);

        var failed = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(failed.getOutput()).contains("error[unwired-code]", "neverCalled");

        var fixed = runner(
                        projectDir, "jakiriFix", "--allow-dirty", "--offline", "--configuration-cache", "--stacktrace")
                .build();
        assertThat(taskOutcome(fixed, ":jakiriFix")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(fixed.getOutput()).contains("jakiri: fixed 1 finding");

        var clean1 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(clean1, ":jakiriCheck")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(clean1.getOutput()).contains("jakiri: no findings");

        var clean2 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(clean2, ":jakiriCheck")).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(clean2.getOutput()).contains("Reusing configuration cache");

        // Editing a Java file invalidates :jakiriCheck and re-runs analysis
        copyFixture("check-and-fix-edited", projectDir);
        var afterEdit = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(afterEdit.getOutput()).contains("error[unwired-code]", "newlyAddedDead");

        // Failing check does not leave a stale stamp; re-running without edits still fails
        var stillFailing = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(stillFailing.getOutput()).contains("error[unwired-code]", "newlyAddedDead");
    }

    @Test
    void ignoreProfilesWorksInSettingsDslAndTaskOption(@TempDir Path projectDir) throws IOException {
        copyFixture("ignore-profiles", projectDir);

        // With slop enabled (only lombok/architecture/experimental ignored), class-could-be-record fires
        var failed = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(failed.getOutput()).contains("warning[class-could-be-record]", "sample.Main.Point");

        // Overriding with --ignore-profile=slop,lombok,architecture,experimental passes cleanly
        var passed = runner(
                        projectDir,
                        "jakiriCheck",
                        "--ignore-profile=slop,lombok,architecture,experimental",
                        "--offline",
                        "--configuration-cache",
                        "-Dorg.gradle.isolated-projects=true",
                        "--stacktrace")
                .build();
        assertThat(taskOutcome(passed, ":jakiriCheck")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(passed.getOutput()).contains("jakiri: no findings");
    }

    @Test
    void modelsFilesDisableModelsAndMetaAnnotationsWorkWithIsolatedProjects(@TempDir Path projectDir)
            throws IOException {
        copyFixture("models-and-meta-annotations", projectDir);

        var result = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(result, ":jakiriCheck")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.getOutput()).contains("jakiri: no findings");
    }

    @Test
    void emptyTestSourceSetAndExcludedBrokenModuleWorkWithConfigurationCacheAndIsolatedProjects(
            @TempDir Path projectDir) throws IOException {
        copyFixture("empty-test-and-excluded", projectDir);

        var run1 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(run1, ":jakiriCheck")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(run1.getOutput()).contains("jakiri: no findings");

        var run2 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(run2, ":jakiriCheck")).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(run2.getOutput()).contains("Reusing configuration cache");
    }

    @Test
    void taskProducedCompileClasspathFilesBuiltBeforeJakiriCheckWithConfigurationCacheAndIsolatedProjects(
            @TempDir Path projectDir) throws IOException {
        copyFixture("task-produced-classpath", projectDir);

        var run1 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(run1, ":app:vendorJar")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(taskOutcome(run1, ":app:setupMapped")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(taskOutcome(run1, ":app:testVendorJar")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(run1.task(":lib:compileJava")).isNull();
        assertThat(run1.task(":app:compileJava")).isNull();
        assertThat(taskOutcome(run1, ":jakiriCheck")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(run1.getOutput()).contains("jakiri: no findings");

        var run2 = runner(projectDir, CHECK_ARGS).build();
        assertThat(taskOutcome(run2, ":jakiriCheck")).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(run2.getOutput()).contains("Reusing configuration cache");
    }

    private static void copyFixture(String fixturePath, Path targetDir) throws IOException {
        var resource = "/fixtures/" + fixturePath;
        var url = Objects.requireNonNull(
                JakiriPluginFunctionalTest.class.getResource(resource), "Missing fixture: " + resource);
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

    private static TaskOutcome taskOutcome(BuildResult result, String path) {
        return Objects.requireNonNull(result.task(path), "missing task " + path).getOutcome();
    }

    private static GradleRunner runner(Path projectDir, String... args) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(args);
    }
}
