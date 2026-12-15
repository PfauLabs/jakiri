package io.github.onemorelint.jakiri.gradle;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JakiriPluginFunctionalTest {
    @Test
    void jakiriCheckAndFixWorkOfflineWithConfigurationCacheAndIsolatedProjects(@TempDir Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), """
                plugins {
                    id("io.github.onemorelint.jakiri")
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
        Files.writeString(appDir.resolve("src/main/java/sample/Main.java"), """
                package sample;
                public class Main {
                    public static void main(String[] args) {}
                    static void neverCalled() {}
                }
                """);

        var failed = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "jakiriCheck",
                        "--offline",
                        "--configuration-cache",
                        "-Dorg.gradle.isolated-projects=true",
                        "--stacktrace"
                )
                .buildAndFail();
        assertThat(failed.getOutput()).contains("error[unwired-code]", "neverCalled");

        var fixed = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "jakiriFix",
                        "--allow-dirty",
                        "--offline",
                        "--configuration-cache",
                        "--stacktrace"
                )
                .build();
        assertThat(fixed.task(":jakiriFix").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(fixed.getOutput()).contains("jakiri: fixed 1 finding");

        var clean1 = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "jakiriCheck",
                        "--offline",
                        "--configuration-cache",
                        "-Dorg.gradle.isolated-projects=true",
                        "--stacktrace"
                )
                .build();
        assertThat(clean1.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(clean1.getOutput()).contains("jakiri: no findings");

        var clean2 = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "jakiriCheck",
                        "--offline",
                        "--configuration-cache",
                        "-Dorg.gradle.isolated-projects=true",
                        "--stacktrace"
                )
                .build();
        assertThat(clean2.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(clean2.getOutput()).contains("Reusing configuration cache");
    }
}
