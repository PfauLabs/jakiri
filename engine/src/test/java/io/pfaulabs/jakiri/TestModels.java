package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

final class TestModels {
    private TestModels() {}

    static Path lombokJar() {
        var raw = System.getProperty("jakiri.lombokJar");
        assertThat(raw).as("jakiri.lombokJar system property").isNotBlank();
        var p = Path.of(raw);
        assertThat(p).isRegularFile();
        return p;
    }

    static Path writeSources(Path base, Map<String, String> files) throws IOException {
        Files.createDirectories(base);
        for (var e : files.entrySet()) {
            var p = base.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        return base;
    }

    static BuildModel.UnitModel unit(
            String unitId, String projectPath, String sourceSet, boolean isTest, Path srcDir, List<String> deps) {
        return unit(unitId, projectPath, sourceSet, isTest, srcDir, deps, List.of());
    }

    static BuildModel.UnitModel unit(
            String unitId,
            String projectPath,
            String sourceSet,
            boolean isTest,
            Path srcDir,
            List<String> deps,
            List<String> externalArtifacts) {
        return new BuildModel.UnitModel(
                unitId,
                projectPath,
                sourceSet,
                isTest,
                false,
                List.of(srcDir),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                deps,
                externalArtifacts,
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
    }

    static BuildModel singleUnitModel(Path dir) {
        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(dir.resolve("src/main/java")),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        return new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
    }

    static Finding.Report analyzeSingleProject(
            Path dir, Map<String, String> mainFiles, Map<String, String> testFiles, boolean isLibrary, String rule)
            throws IOException {
        return analyzeSingleProject(dir, mainFiles, testFiles, isLibrary, List.of(), List.of(), 21, Set.of(rule));
    }

    static Finding.Report analyzeSingleProject(
            Path dir,
            Map<String, String> mainFiles,
            Map<String, String> testFiles,
            boolean isLibrary,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            int release,
            Set<String> rules)
            throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        var relStr = Integer.toString(release);
        writeSources(mainSrc, mainFiles);
        var units = new ArrayList<BuildModel.UnitModel>();
        units.add(new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                isLibrary,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                classpath,
                annotationProcessorPath,
                List.of(),
                List.of(),
                release,
                relStr,
                relStr,
                "UTF-8",
                List.of()));
        if (!testFiles.isEmpty()) {
            writeSources(testSrc, testFiles);
            units.add(new BuildModel.UnitModel(
                    ":/test",
                    ":",
                    "test",
                    true,
                    false,
                    List.of(testSrc),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    classpath,
                    annotationProcessorPath,
                    List.of(":/main"),
                    List.of(),
                    release,
                    relStr,
                    relStr,
                    "UTF-8",
                    List.of()));
        }
        var model = new BuildModel(dir, units, Set.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, new TreeSet<>(rules), null, Map.of(), Set.of())
                .report();
    }

    static void writeModelJson(
            Path modelDir, String fileName, String projectPath, Path projectDir, Path javaDir, String depsJson)
            throws IOException {
        writeModelJson(modelDir, fileName, projectPath, projectDir, javaDir, depsJson, false, "[]", "[]");
    }

    static void writeModelJson(
            Path modelDir,
            String fileName,
            String projectPath,
            Path projectDir,
            Path javaDir,
            String depsJson,
            boolean hasSourceGenTaskDeps,
            String classpathJson,
            String annotationProcessorPathJson)
            throws IOException {
        Files.createDirectories(modelDir);
        Files.writeString(modelDir.resolve(fileName), """
                {
                  "formatVersion": 2,
                  "jakiriVersion": "%s",
                  "projectPath": "%s",
                  "buildDir": "%s",
                  "isLibrary": false,
                  "hasSourceGenTaskDeps": %s,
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
                      "classpath": %s,
                      "directClasspath": [],
                      "annotationProcessorPath": %s,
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
                        Version.CURRENT,
                        projectPath,
                        projectDir.resolve("build").toString().replace("\\", "\\\\"),
                        hasSourceGenTaskDeps,
                        javaDir.toString().replace("\\", "\\\\"),
                        classpathJson,
                        annotationProcessorPathJson,
                        depsJson));
    }
}
