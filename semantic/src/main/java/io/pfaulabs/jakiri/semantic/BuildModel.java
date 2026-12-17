package io.pfaulabs.jakiri.semantic;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Normalized whole-build model passed from the Gradle loader to the JavacTask semantic extractor.
 */
public record BuildModel(
        Path rootDir,
        List<UnitModel> units,
        Set<String> usedByExcluded,
        List<String> mainClasses,
        List<String> manifestClasses
) {
    public BuildModel {
        units = List.copyOf(units);
        usedByExcluded = Collections.unmodifiableSet(new TreeSet<>(usedByExcluded));
        mainClasses = List.copyOf(mainClasses);
        manifestClasses = List.copyOf(manifestClasses);
    }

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
            Integer release,
            String sourceCompatibility,
            String targetCompatibility,
            String encoding,
            List<String> compilerArgs
    ) {
        public UnitModel(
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
                Integer release,
                String sourceCompatibility,
                String targetCompatibility,
                String encoding,
                List<String> compilerArgs
        ) {
            this(
                    unitId, projectPath, sourceSet, isTest, isLibrary,
                    javaDirs, generatedDirs, otherSourceDirs, otherClassesDirs, resourceDirs,
                    classpath, annotationProcessorPath, dependencies, List.of(),
                    release, sourceCompatibility, targetCompatibility, encoding, compilerArgs
            );
        }

        public UnitModel {
            javaDirs = List.copyOf(javaDirs);
            generatedDirs = List.copyOf(generatedDirs);
            otherSourceDirs = List.copyOf(otherSourceDirs);
            otherClassesDirs = List.copyOf(otherClassesDirs);
            resourceDirs = List.copyOf(resourceDirs);
            classpath = List.copyOf(classpath);
            annotationProcessorPath = List.copyOf(annotationProcessorPath);
            dependencies = List.copyOf(dependencies);
            externalArtifacts = externalArtifacts == null ? List.of() : List.copyOf(externalArtifacts);
            compilerArgs = List.copyOf(compilerArgs);
        }
    }
}
