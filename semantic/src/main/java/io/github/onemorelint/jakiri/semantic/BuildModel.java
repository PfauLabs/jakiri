package io.github.onemorelint.jakiri.semantic;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Normalized whole-build model passed from the Gradle loader to the JavacTask semantic extractor.
 */
public record BuildModel(
        Path rootDir,
        List<UnitModel> units,
        Set<String> excludedProjects,
        Set<String> usedByExcluded,
        List<String> mainClasses,
        List<String> manifestClasses,
        List<String> notes
) {
    public BuildModel {
        units = List.copyOf(units);
        excludedProjects = Set.copyOf(new TreeSet<>(excludedProjects));
        usedByExcluded = Set.copyOf(new TreeSet<>(usedByExcluded));
        mainClasses = List.copyOf(mainClasses);
        manifestClasses = List.copyOf(manifestClasses);
        notes = List.copyOf(notes);
    }

    public record UnitModel(
            String unitId,
            String projectPath,
            String sourceSet,
            Path projectDir,
            Path buildDir,
            boolean isTest,
            boolean isLibrary,
            List<Path> javaDirs,
            List<Path> generatedDirs,
            List<Path> otherSourceDirs,
            List<Path> resourceDirs,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            List<String> dependencies,
            Integer release,
            String sourceCompatibility,
            String targetCompatibility,
            String encoding,
            List<String> compilerArgs,
            Integer jdkVersion,
            Path jdkHome
    ) {
        public UnitModel {
            javaDirs = List.copyOf(javaDirs);
            generatedDirs = List.copyOf(generatedDirs);
            otherSourceDirs = List.copyOf(otherSourceDirs);
            resourceDirs = List.copyOf(resourceDirs);
            classpath = List.copyOf(classpath);
            annotationProcessorPath = List.copyOf(annotationProcessorPath);
            dependencies = List.copyOf(dependencies);
            compilerArgs = List.copyOf(compilerArgs);
        }
    }

    static Map<String, UnitModel> indexById(List<UnitModel> units) {
        Map<String, UnitModel> map = new TreeMap<>();
        for (UnitModel u : units) {
            map.put(u.unitId(), u);
        }
        return map;
    }
}
