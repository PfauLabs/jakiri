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

    @Test
    void jakiriCheckAndFixWorkOfflineWithConfigurationCacheAndIsolatedProjects(@TempDir Path projectDir) throws IOException {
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
        Files.writeString(mainJava, """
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
    }

    @Test
    void ignoreProfilesWorksInSettingsDslAndTaskOption(@TempDir Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), """
                plugins {
                    id("io.pfaulabs.jakiri")
                }
                rootProject.name = "ignore-profiles-sample"
                include(":app")
                jakiri {
                    ignoreProfiles.add("lombok")
                    ignoreProfiles.add("architecture")
                    ignoreProfiles.add("experimental")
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
                    public static void main(String[] args) {
                        var p = new Point(1, 2);
                        System.out.println(p.getX() + p.getY());
                    }
                    public static class Point {
                        private final int x;
                        private final int y;
                        public Point(int x, int y) { this.x = x; this.y = y; }
                        public int getX() { return x; }
                        public int getY() { return y; }
                    }
                }
                """);

        // With slop enabled (only lombok/architecture/experimental ignored), class-could-be-record fires
        var failed = runner(projectDir, CHECK_ARGS).buildAndFail();
        assertThat(failed.getOutput()).contains("warning[class-could-be-record]", "sample.Main.Point");

        // Overriding with --ignore-profile=slop,lombok,architecture,experimental passes cleanly
        var passed = runner(projectDir,
                "jakiriCheck", "--ignore-profile=slop,lombok,architecture,experimental",
                "--offline", "--configuration-cache", "-Dorg.gradle.isolated-projects=true", "--stacktrace"
        ).build();
        assertThat(passed.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(passed.getOutput()).contains("jakiri: no findings");
    }

    @Test
    void modelsFilesDisableModelsAndMetaAnnotationsWorkWithIsolatedProjects(@TempDir Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("custom-models.toml"), """
                [reflection]
                payload_param_annotations = ["sample.InternalQuery"]
                """);
        Files.writeString(projectDir.resolve("settings.gradle.kts"), """
                plugins {
                    id("io.pfaulabs.jakiri")
                }
                rootProject.name = "models-sample"
                include(":app")
                jakiri {
                    profile.set("slop")
                    modelsFiles.add("custom-models.toml")
                    disableModels.add("hibernate")
                    metaAnnotations.set("project")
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
                import java.lang.annotation.*;

                @Retention(RetentionPolicy.RUNTIME)
                @Target({ElementType.PARAMETER, ElementType.ANNOTATION_TYPE})
                @interface InternalQuery {}

                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.PARAMETER)
                @InternalQuery
                @interface WrappedQuery {}

                class Filter {
                    private String status;
                    Filter(String status) { this.status = status; }
                }

                public class Main {
                    public static void main(String[] args) {
                        send(new Filter("OK"));
                    }
                    static void send(@WrappedQuery Filter f) {
                        System.out.println(f.getClass().getName());
                    }
                }
                """);

        var result = runner(projectDir, CHECK_ARGS).build();
        assertThat(result.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.getOutput()).contains("jakiri: no findings");
    }

    @Test
    void emptyTestSourceSetAndExcludedBrokenModuleWorkWithConfigurationCacheAndIsolatedProjects(@TempDir Path projectDir)
            throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), """
                plugins {
                    id("io.pfaulabs.jakiri")
                }
                rootProject.name = "issue39-plugin"
                include(":app", ":extra", ":excluded")
                jakiri {
                    only.set(listOf("unwired-code"))
                    exclude.add(":excluded")
                }
                """);

        var appDir = projectDir.resolve("app");
        Files.createDirectories(appDir.resolve("src/main/java/app"));
        Files.writeString(appDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                """);
        Files.writeString(appDir.resolve("src/main/java/app/Main.java"), """
                package app;
                public class Main {
                    public static void main(String[] args) {}
                }
                """);

        var extraDir = projectDir.resolve("extra");
        Files.createDirectories(extraDir.resolve("src/main/java/extra"));
        Files.writeString(extraDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                dependencies {
                    testImplementation("com.fasterxml.jackson.core:jackson-core")
                }
                """);
        Files.writeString(extraDir.resolve("src/main/java/extra/Extra.java"), """
                package extra;
                public class Extra {
                    public static void main(String[] args) {}
                }
                """);

        var excludedDir = projectDir.resolve("excluded");
        Files.createDirectories(excludedDir.resolve("src/main/java/excluded"));
        Files.writeString(excludedDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                dependencies {
                    implementation("com.fasterxml.jackson.core:jackson-core")
                }
                """);
        Files.writeString(excludedDir.resolve("src/main/java/excluded/Broken.java"), """
                package excluded;
                public class Broken {}
                """);

        var run1 = runner(projectDir, CHECK_ARGS).build();
        assertThat(run1.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(run1.getOutput()).contains("jakiri: no findings");

        var run2 = runner(projectDir, CHECK_ARGS).build();
        assertThat(run2.task(":jakiriCheck").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(run2.getOutput()).contains("Reusing configuration cache");
    }

    private static GradleRunner runner(Path projectDir, String... args) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(args);
    }
}
