package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class TestModels {
    private static final Pattern PACKAGE_DECL = Pattern.compile("^package\\s+([\\w.]+)\\s*;");

    private TestModels() {}

    static Path copyFixture(String fixturePath, Path targetDir) throws IOException {
        copyFixtureSource(resolveFixture(fixturePath), targetDir);
        return targetDir;
    }

    static Path copyFixtures(Path targetDir, String... fixturePaths) throws IOException {
        for (var fixturePath : fixturePaths) {
            copyFixtureSource(resolveFixture(fixturePath), targetDir);
        }
        return targetDir;
    }

    static String readFixture(String fixturePath) throws IOException {
        return Files.readString(resolveFixture(fixturePath), StandardCharsets.UTF_8);
    }

    static void copyGradleWrapper(Path targetDir) throws IOException {
        var repoRoot = Path.of(System.getProperty("jakiri.repoRoot"));
        for (var rel : List.of(
                "gradlew",
                "gradlew.bat",
                "gradle/wrapper/gradle-wrapper.jar",
                "gradle/wrapper/gradle-wrapper.properties")) {
            var src = repoRoot.resolve(rel);
            var dst = targetDir.resolve(rel);
            Files.createDirectories(dst.getParent());
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            if (rel.equals("gradlew")) {
                dst.toFile().setExecutable(true);
            }
        }
    }

    static BuildModel singleProjectFixtureModel(
            Path dir,
            String fixturePath,
            boolean isLibrary,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            int release)
            throws IOException {
        var source = resolveFixture(fixturePath);
        var mainSrc = dir.resolve("src/main/java");
        var relStr = Integer.toString(release);
        var units = new ArrayList<BuildModel.UnitModel>();
        if (Files.isDirectory(source) && Files.isDirectory(source.resolve("main"))) {
            copyTree(source.resolve("main"), mainSrc);
            var resourceDirs = List.<Path>of();
            var resFixture = source.resolve("resources");
            if (Files.isDirectory(resFixture)) {
                var resDir = dir.resolve("src/main/resources");
                copyTree(resFixture, resDir);
                resourceDirs = List.of(resDir);
            }
            units.add(unitBuilder(":", "main")
                    .isLibrary(isLibrary)
                    .javaDirs(List.of(mainSrc))
                    .resourceDirs(resourceDirs)
                    .classpath(classpath)
                    .annotationProcessorPath(annotationProcessorPath)
                    .release(release)
                    .sourceCompatibility(relStr)
                    .targetCompatibility(relStr)
                    .build());
            var testFixture = source.resolve("test");
            if (Files.isDirectory(testFixture)) {
                var testSrc = dir.resolve("src/test/java");
                copyTree(testFixture, testSrc);
                units.add(unitBuilder(":", "test")
                        .isTest(true)
                        .javaDirs(List.of(testSrc))
                        .classpath(classpath)
                        .annotationProcessorPath(annotationProcessorPath)
                        .dependencies(List.of(":/main"))
                        .release(release)
                        .sourceCompatibility(relStr)
                        .targetCompatibility(relStr)
                        .build());
            }
        } else {
            copyFixtureSource(source, mainSrc);
            units.add(unitBuilder(":", "main")
                    .isLibrary(isLibrary)
                    .javaDirs(List.of(mainSrc))
                    .classpath(classpath)
                    .annotationProcessorPath(annotationProcessorPath)
                    .release(release)
                    .sourceCompatibility(relStr)
                    .targetCompatibility(relStr)
                    .build());
        }
        return new BuildModel(dir, units, Set.of(), List.of(), List.of());
    }

    static Finding.Report analyzeFixture(Path dir, String fixturePath, String... rules) throws IOException {
        return analyzeFixture(dir, fixturePath, false, Configuration.EMPTY, List.of(), List.of(), 21, Set.of(rules));
    }

    static Finding.Report analyzeFixture(Path dir, String fixturePath, boolean isLibrary, String... rules)
            throws IOException {
        return analyzeFixture(
                dir, fixturePath, isLibrary, Configuration.EMPTY, List.of(), List.of(), 21, Set.of(rules));
    }

    static Finding.Report analyzeFixture(
            Path dir, String fixturePath, boolean isLibrary, Configuration config, String... rules) throws IOException {
        return analyzeFixture(dir, fixturePath, isLibrary, config, List.of(), List.of(), 21, Set.of(rules));
    }

    static Finding.Report analyzeFixture(
            Path dir,
            String fixturePath,
            boolean isLibrary,
            Configuration config,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            int release,
            Set<String> rules)
            throws IOException {
        var model = singleProjectFixtureModel(dir, fixturePath, isLibrary, classpath, annotationProcessorPath, release);
        return Analyzer.analyze(model, config, new TreeSet<>(rules), null, Map.of(), Set.of())
                .report();
    }

    static Finding.Report analyzeLombokFixture(Path dir, String fixturePath, String... rules) throws IOException {
        var jars = List.of(lombokJar());
        return analyzeFixture(dir, fixturePath, false, Configuration.EMPTY, jars, jars, 21, Set.of(rules));
    }

    static Finding.Report analyzeLombokFixture(Path dir, String fixturePath, boolean isLibrary, String... rules)
            throws IOException {
        var jars = List.of(lombokJar());
        return analyzeFixture(dir, fixturePath, isLibrary, Configuration.EMPTY, jars, jars, 21, Set.of(rules));
    }

    private static Path resolveFixture(String fixturePath) {
        var resource = "/fixtures/" + fixturePath;
        var url = Objects.requireNonNull(TestModels.class.getResource(resource), "Missing fixture: " + resource);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Invalid fixture URI: " + url, e);
        }
    }

    private static void copyFixtureSource(Path source, Path targetDir) throws IOException {
        if (Files.isDirectory(source)) {
            copyTree(source, targetDir);
            return;
        }
        var destDir = targetDir;
        for (var line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
            var matcher = PACKAGE_DECL.matcher(line.trim());
            if (matcher.matches()) {
                destDir = targetDir.resolve(matcher.group(1).replace('.', '/'));
                break;
            }
        }
        Files.createDirectories(destDir);
        Files.copy(source, destDir.resolve(source.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyTree(Path sourceDir, Path targetDir) throws IOException {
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
        return unitBuilder(projectPath, sourceSet)
                .unitId(unitId)
                .isTest(isTest)
                .javaDirs(List.of(srcDir))
                .dependencies(deps)
                .externalArtifacts(externalArtifacts)
                .build();
    }

    static BuildModel.UnitModel.UnitModelBuilder unitBuilder(String projectPath, String sourceSet) {
        return BuildModel.UnitModel.builder()
                .unitId(projectPath + "/" + sourceSet)
                .projectPath(projectPath)
                .sourceSet(sourceSet)
                .release(21)
                .sourceCompatibility("21")
                .targetCompatibility("21")
                .encoding("UTF-8");
    }

    static BuildModel singleUnitModel(Path dir) {
        var unit = unitBuilder(":", "main")
                .javaDirs(List.of(dir.resolve("src/main/java")))
                .build();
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
        var resources = dir.resolve("src/main/resources");
        var units = new ArrayList<BuildModel.UnitModel>();
        units.add(unitBuilder(":", "main")
                .isLibrary(isLibrary)
                .javaDirs(List.of(mainSrc))
                .resourceDirs(Files.isDirectory(resources) ? List.of(resources) : List.of())
                .classpath(classpath)
                .annotationProcessorPath(annotationProcessorPath)
                .release(release)
                .sourceCompatibility(relStr)
                .targetCompatibility(relStr)
                .build());
        if (!testFiles.isEmpty()) {
            writeSources(testSrc, testFiles);
            units.add(unitBuilder(":", "test")
                    .isTest(true)
                    .javaDirs(List.of(testSrc))
                    .classpath(classpath)
                    .annotationProcessorPath(annotationProcessorPath)
                    .dependencies(List.of(":/main"))
                    .release(release)
                    .sourceCompatibility(relStr)
                    .targetCompatibility(relStr)
                    .build());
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
