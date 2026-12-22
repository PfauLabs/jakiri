package io.pfaulabs.jakiri.semantic;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * Normalized whole-build model passed from the Gradle loader to the JavacTask semantic extractor.
 */
public record BuildModel(
        Path rootDir,
        List<UnitModel> units,
        Set<String> usedByExcluded,
        List<String> mainClasses,
        List<String> manifestClasses) {
    public BuildModel {
        units = List.copyOf(units);
        usedByExcluded =
                usedByExcluded.isEmpty() ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(usedByExcluded));
        mainClasses = List.copyOf(mainClasses);
        manifestClasses = List.copyOf(manifestClasses);
    }

    @Builder
    public record UnitModel(
            String unitId,
            String projectPath,
            String sourceSet,
            boolean isTest,
            boolean isLibrary,
            List<Path> javaDirs,
            List<Path> generatedDirs,
            List<Path> otherSourceDirs,
            List<Path> otherClassesDirs,
            List<Path> resourceDirs,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            List<String> dependencies,
            List<String> externalArtifacts,
            List<String> testSelections,
            @Nullable Integer release,
            @Nullable String sourceCompatibility,
            @Nullable String targetCompatibility,
            @Nullable String encoding,
            List<String> compilerArgs) {
        public UnitModel {
            javaDirs = immutableList(javaDirs);
            generatedDirs = immutableList(generatedDirs);
            otherSourceDirs = immutableList(otherSourceDirs);
            otherClassesDirs = immutableList(otherClassesDirs);
            resourceDirs = immutableList(resourceDirs);
            classpath = immutableList(classpath);
            annotationProcessorPath = immutableList(annotationProcessorPath);
            dependencies = immutableList(dependencies);
            externalArtifacts = immutableList(externalArtifacts);
            testSelections = immutableList(testSelections);
            compilerArgs = immutableList(compilerArgs);
        }

        private static <T> List<T> immutableList(@Nullable List<T> items) {
            return items == null || items.isEmpty() ? List.of() : List.copyOf(items);
        }
    }
}
