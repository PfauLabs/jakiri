package io.pfaulabs.jakiri.gradle;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JakiriPluginFunctionalTest {
    private static final String[] CHECK_ARGS = {
            "jakiriCheck",
            "--offline",
            "--configuration-cache",
            "-Dorg.gradle.isolated-projects=true",
            "--stacktrace"
    };

    private static Path writeSampleProject(Path projectDir, String mainJavaSource) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), """
                plugins {
                    id("io.pfaulabs.jakiri")
                }
                rootProject.name = "sample"
                include(":app")
                jakiri {
                    only.set(listOf("unwired-code"))
                }
                """);
        var appDir = projectDir.resolve("app");
        Files.createDirectories(appDir.resolve("src/main/java/sample"));
        Files.writeString(appDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                """);
        var mainJava = appDir.resolve("src/main/java/sample/Main.java");
        Files.writeString(mainJava, mainJavaSource);
        return mainJava;
    }

    @Test
    void jakiriCheckAndFixWorkOfflineWithConfigurationCacheAndIsolatedProjects(@TempDir Path projectDir) throws IOException {
        writeSampleProject(projectDir, """
                package sample;
                public class Main {
                    public static void main(String[] args) {}
                    static void neverCalled() {}
                }
                """);

        var failed = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(failed.getOutput()).contains("error[unwired-code]", "neverCalled");

        var fixed = runner(projectDir,
                "jakiriFix", "--allow-dirty", "--offline", "--configuration-cache", "--stacktrace"
        ).build();
        assertThat(fixed.task(":jakiriFix").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(fixed.getOutput()).contains("jakiri: fixed 1 finding");

        var clean1 = runner(projectDir, CHECK_ARGS).build();
        assertThat(clean1.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(clean1.getOutput()).contains("jakiri: no findings");

        var clean2 = runner(projectDir, CHECK_ARGS).build();
        assertThat(clean2.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(clean2.getOutput()).contains("Reusing configuration cache");
    }

    @Test
    void jakiriCheckIsUpToDateUntilJavaSourceChanges(@TempDir Path projectDir) throws IOException {
        var mainJava = writeSampleProject(projectDir, """
                package sample;
                public class Main {
                    public static void main(String[] args) {}
                }
                """);

        var first = runner(projectDir, CHECK_ARGS).build();
        assertThat(first.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(first.getOutput()).contains("jakiri: no findings");

        var second = runner(projectDir, CHECK_ARGS).build();
        assertThat(second.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(second.getOutput()).contains("Reusing configuration cache");

        // Editing a Java file invalidates :jakiriCheck and re-runs analysis
        Files.writeString(mainJava, """
                package sample;
                public class Main {
                    public static void main(String[] args) {}
                    static void newlyAddedDead() {}
                }
                """);
        var afterEdit = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(afterEdit.getOutput()).contains("error[unwired-code]", "newlyAddedDead");

        // Failing check does not leave a stale stamp; re-running without edits still fails
        var stillFailing = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(stillFailing.getOutput()).contains("error[unwired-code]", "newlyAddedDead");

        // Fixing the Java file re-runs :jakiriCheck and restores UP-TO-DATE on subsequent runs
        Files.writeString(mainJava, """
                package sample;
                public class Main {
                    public static void main(String[] args) {
                        usedHelper();
                    }
                    static void usedHelper() {}
                }
                """);
        var afterFix = runner(projectDir, CHECK_ARGS).build();
        assertThat(afterFix.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(afterFix.getOutput()).contains("jakiri: no findings");

        var upToDateAgain = runner(projectDir, CHECK_ARGS).build();
        assertThat(upToDateAgain.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(upToDateAgain.getOutput()).contains("Reusing configuration cache");
    }

    private static GradleRunner runner(Path projectDir, String... args) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(args);
    }
}
