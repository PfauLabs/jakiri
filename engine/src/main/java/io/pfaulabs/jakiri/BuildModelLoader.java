package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Resolves either a Gradle or Maven (3.x / 4.x) build root and dispatches to the matching loader.
 */
@UtilityClass
final class BuildModelLoader {
    enum BuildSystem {
        GRADLE,
        MAVEN
    }

    record BuildRoot(BuildSystem system, Path rootDir) {}

    static BuildRoot findBuildRoot(Path start) {
        var abs = start.toAbsolutePath().normalize();
        if (!Files.isDirectory(abs)) {
            throw new ToolError("path is not an existing directory: " + start);
        }
        var gradleRoot = findGradleRoot(abs);
        var mavenRoot = MavenModelLoader.findMavenRoot(abs);

        if (gradleRoot != null && mavenRoot != null) {
            // Dual-build repositories (e.g. build.gradle + pom.xml at the same root) prefer Gradle;
            // otherwise pick the closer enclosing build root.
            if (gradleRoot.equals(mavenRoot) || gradleRoot.getNameCount() >= mavenRoot.getNameCount()) {
                return new BuildRoot(BuildSystem.GRADLE, gradleRoot);
            }
            return new BuildRoot(BuildSystem.MAVEN, mavenRoot);
        }
        if (gradleRoot != null) {
            return new BuildRoot(BuildSystem.GRADLE, gradleRoot);
        }
        if (mavenRoot != null) {
            return new BuildRoot(BuildSystem.MAVEN, mavenRoot);
        }
        throw new ToolError("no Gradle or Maven build found at or above " + start
                + " (expected settings.gradle.kts, settings.gradle, build.gradle.kts, build.gradle, or pom.xml)");
    }

    static BuildModel load(BuildRoot buildRoot, Set<String> excludedProjects) {
        return switch (buildRoot.system()) {
            case GRADLE -> GradleModelLoader.loadFromGradle(buildRoot.rootDir(), excludedProjects);
            case MAVEN -> MavenModelLoader.loadFromMaven(buildRoot.rootDir(), excludedProjects);
        };
    }

    private static @Nullable Path findGradleRoot(Path abs) {
        var cur = abs;
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("settings.gradle.kts"))
                    || Files.isRegularFile(cur.resolve("settings.gradle"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        if (Files.isRegularFile(abs.resolve("build.gradle.kts")) || Files.isRegularFile(abs.resolve("build.gradle"))) {
            return abs;
        }
        return null;
    }
}
