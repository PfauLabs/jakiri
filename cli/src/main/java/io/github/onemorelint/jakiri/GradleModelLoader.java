package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.core.ToolError;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import io.github.onemorelint.jakiri.semantic.BuildModel.UnitModel;
import io.github.onemorelint.jakiri.semantic.Json;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Resolves a Gradle build root and loads its {@link BuildModel}, either by invoking Gradle with
 * the bundled ephemeral {@code jakiri-model.init.gradle} in {@code $TMPDIR} (CLI mode) or by
 * reading pre-generated model JSON files from {@code modelDir} (Gradle plugin mode).
 */
final class GradleModelLoader {
    private static final int MODEL_FORMAT_VERSION = 1;
    private static final String INIT_SCRIPT_RESOURCE = "/io/github/onemorelint/jakiri/jakiri-model.init.gradle";

    private GradleModelLoader() {}

    static Path findBuildRoot(Path start) {
        Path abs = start.toAbsolutePath().normalize();
        if (!Files.isDirectory(abs)) {
            throw new ToolError("path is not an existing directory: " + start);
        }
        Path cur = abs;
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("settings.gradle.kts"))
                    || Files.isRegularFile(cur.resolve("settings.gradle"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        if (Files.isRegularFile(abs.resolve("build.gradle.kts"))
                || Files.isRegularFile(abs.resolve("build.gradle"))) {
            return abs;
        }
        if (Files.isRegularFile(abs.resolve("pom.xml"))) {
            throw new ToolError("Maven (pom.xml) builds are not supported; jakiri requires a Gradle build");
        }
        throw new ToolError("no Gradle build found at or above " + start
                + " (expected settings.gradle.kts, settings.gradle, build.gradle.kts, or build.gradle)");
    }

    static BuildModel loadFromGradle(Path buildRoot, Set<String> excludedProjects) {
        Path tmpDir = null;
        try {
            tmpDir = Files.createTempDirectory("jakiri-");
            Path initScript = tmpDir.resolve("jakiri-model.init.gradle");
            Path modelDir = tmpDir.resolve("model");
            Files.createDirectories(modelDir);

            try (InputStream in = GradleModelLoader.class.getResourceAsStream(INIT_SCRIPT_RESOURCE)) {
                if (in == null) {
                    throw new ToolError("internal error: missing " + INIT_SCRIPT_RESOURCE);
                }
                Files.copy(in, initScript);
            }

            List<String> cmd = new ArrayList<>();
            Path wrapper = resolveGradleCommand(buildRoot);
            if (wrapper != null) {
                cmd.add(wrapper.toString());
            } else {
                cmd.add(isWindows() ? "gradle.bat" : "gradle");
            }
            cmd.add("--init-script");
            cmd.add(initScript.toString());
            cmd.add("-Pjakiri.modelDir=" + modelDir);
            cmd.add("-Pjakiri.version=" + Version.CURRENT);
            cmd.add("--no-configuration-cache");
            cmd.add("-Dorg.gradle.isolated-projects=false");
            cmd.add("--warning-mode=none");
            cmd.add("--console=plain");
            cmd.add("--quiet");
            cmd.add("jakiriModel");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(buildRoot.toFile());
            pb.redirectErrorStream(true);
            // Never leak jakiri's own env vars into child Gradle processes.
            Map<String, String> env = pb.environment();
            List<String> toRemove = new ArrayList<>();
            for (String k : env.keySet()) {
                if (k.startsWith("JAKIRI_")) {
                    toRemove.add(k);
                }
            }
            for (String k : toRemove) {
                env.remove(k);
            }

            Process proc = pb.start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = proc.waitFor();
            if (code != 0) {
                throw new ToolError("Gradle model task failed (exit " + code + "):\n" + output.trim());
            }
            return readModelDir(buildRoot, modelDir, excludedProjects);
        } catch (ToolError e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running Gradle model task", e);
        } catch (IOException e) {
            throw new ToolError("failed to run Gradle model task: " + e.getMessage(), e);
        } finally {
            if (tmpDir != null) {
                deleteRecursively(tmpDir);
            }
        }
    }

    static BuildModel readModelDir(Path buildRoot, Path modelDir, Set<String> excludedProjects) {
        if (!Files.isDirectory(modelDir)) {
            throw new ToolError("Gradle model directory does not exist: " + modelDir);
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(modelDir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            throw new ToolError("cannot read model directory " + modelDir + ": " + e.getMessage(), e);
        }
        if (files.isEmpty()) {
            throw new ToolError("Gradle produced no jakiri model files in " + modelDir);
        }

        record RawProject(
                String projectPath,
                Path projectDir,
                Path buildDir,
                boolean isLibrary,
                Integer jdkVersion,
                Path jdkHome,
                List<String> mainClasses,
                List<String> manifestClasses,
                Map<String, List<Path>> artifacts,
                List<Json.Obj> rawUnits
        ) {}

        Map<String, RawProject> projects = new TreeMap<>();
        for (Path f : files) {
            try {
                Json.Obj obj = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
                int fmt = obj.intOr("formatVersion", -1);
                if (fmt != MODEL_FORMAT_VERSION) {
                    throw new ToolError("stale Gradle model format version " + fmt
                            + " in " + f.getFileName() + " (expected " + MODEL_FORMAT_VERSION + ")");
                }
                String ver = obj.string("jakiriVersion");
                if (ver != null && !ver.equals(Version.CURRENT)) {
                    throw new ToolError("stale Gradle model written by jakiri " + ver
                            + " (current is " + Version.CURRENT + ")");
                }
                String projectPath = obj.requireString("projectPath");
                Path projectDir = Path.of(obj.requireString("projectDir"));
                Path buildDir = Path.of(obj.requireString("buildDir"));
                boolean isLibrary = obj.boolOr("isLibrary", false);
                Integer jdkVersion = obj.intOrNull("jdkVersion");
                String jdkHomeStr = obj.string("jdkHome");
                Path jdkHome = jdkHomeStr == null ? null : Path.of(jdkHomeStr);
                List<String> mainClasses = obj.stringList("mainClasses");
                List<String> manifestClasses = obj.stringList("manifestClasses");

                Map<String, List<Path>> artifacts = new TreeMap<>();
                Json.Obj artsObj = obj.object("artifacts");
                if (artsObj != null) {
                    for (String k : artsObj.fields().keySet()) {
                        List<Path> paths = artsObj.stringList(k).stream().map(Path::of).toList();
                        artifacts.put(k, paths);
                    }
                }
                List<Json.Obj> rawUnits = new ArrayList<>();
                for (Json.Value u : obj.array("units").items()) {
                    if (u instanceof Json.Obj uo) {
                        rawUnits.add(uo);
                    }
                }
                projects.put(projectPath, new RawProject(
                        projectPath, projectDir, buildDir, isLibrary, jdkVersion, jdkHome,
                        mainClasses, manifestClasses, artifacts, rawUnits
                ));
            } catch (IOException | IllegalArgumentException e) {
                throw new ToolError("invalid model file " + f.getFileName() + ": " + e.getMessage(), e);
            }
        }

        // Compute normalized excluded project set (supports prefix `:legacy` -> `:legacy:*`)
        Set<String> excluded = new TreeSet<>();
        for (String projPath : projects.keySet()) {
            if (isProjectExcluded(projPath, excludedProjects)) {
                excluded.add(projPath);
            }
        }

        // Build project dependency graph to compute `usedByExcluded`
        Map<String, Set<String>> projectDeps = new TreeMap<>();
        for (RawProject rp : projects.values()) {
            Set<String> deps = new TreeSet<>();
            for (Json.Obj uo : rp.rawUnits()) {
                for (String depUnit : uo.stringList("dependencies")) {
                    int slash = depUnit.lastIndexOf('/');
                    if (slash > 0) {
                        String depProj = depUnit.substring(0, slash);
                        if (!depProj.equals(rp.projectPath())) {
                            deps.add(depProj);
                        }
                    }
                }
            }
            projectDeps.put(rp.projectPath(), deps);
        }

        Set<String> usedByExcluded = new TreeSet<>();
        List<String> queue = new ArrayList<>(excluded);
        while (!queue.isEmpty()) {
            String cur = queue.remove(queue.size() - 1);
            for (String dep : projectDeps.getOrDefault(cur, Set.of())) {
                if (!excluded.contains(dep) && usedByExcluded.add(dep)) {
                    queue.add(dep);
                }
            }
        }

        // Collect all analyzed buildDirs so directClasspath doesn't accidentally point at uncompiled sibling Java outputs
        Set<Path> analyzedBuildDirs = new TreeSet<>();
        for (RawProject rp : projects.values()) {
            if (!excluded.contains(rp.projectPath())) {
                analyzedBuildDirs.add(rp.buildDir().toAbsolutePath().normalize());
            }
        }

        List<UnitModel> units = new ArrayList<>();
        Set<String> mainClasses = new TreeSet<>();
        Set<String> manifestClasses = new TreeSet<>();
        List<String> notes = new ArrayList<>();

        for (RawProject rp : projects.values()) {
            if (excluded.contains(rp.projectPath())) {
                continue;
            }
            mainClasses.addAll(rp.mainClasses());
            manifestClasses.addAll(rp.manifestClasses());

            for (Json.Obj uo : rp.rawUnits()) {
                String ss = uo.requireString("sourceSet");
                String unitId = rp.projectPath() + "/" + ss;
                boolean isTest = isTestSourceSet(ss);

                List<Path> javaDirs = uo.stringList("javaDirs").stream().map(Path::of).toList();
                List<Path> genDirs = uo.stringList("generatedDirs").stream().map(Path::of).toList();
                List<Path> otherDirs = uo.stringList("otherSourceDirs").stream().map(Path::of).toList();
                List<Path> resDirs = uo.stringList("resourceDirs").stream().map(Path::of).toList();

                List<Path> cp = new ArrayList<>();
                Set<Path> seenCp = new TreeSet<>();
                for (String s : uo.stringList("classpath")) {
                    Path p = Path.of(s).toAbsolutePath().normalize();
                    if (seenCp.add(p)) cp.add(p);
                }
                for (String s : uo.stringList("directClasspath")) {
                    Path p = Path.of(s).toAbsolutePath().normalize();
                    if (isUnderAny(p, analyzedBuildDirs) && p.toString().contains("/classes/java/")) {
                        continue;
                    }
                    if (seenCp.add(p) && Files.exists(p)) cp.add(p);
                }
                Set<String> depSet = new TreeSet<>();
                for (String d : uo.stringList("dependencies")) {
                    int slash = d.lastIndexOf('/');
                    String p = slash > 0 ? d.substring(0, slash) : d;
                    if (!excluded.contains(p)) {
                        depSet.add(d);
                    }
                }
                // For dependencies on excluded projects, add their consumable variant jars;
                // for analyzed projects, also resolve custom source-set variants (e.g. `testArtifacts` -> `test`,
                // `processStarterApiElements` -> `processStarter`).
                for (Json.Value pv : uo.array("projectVariants").items()) {
                    if (pv instanceof Json.Obj pvo) {
                        String depProj = pvo.string("project");
                        String variant = pvo.string("variant");
                        if (depProj == null || variant == null) continue;
                        RawProject depRp = projects.get(depProj);
                        if (depRp == null) continue;
                        if (excluded.contains(depProj)) {
                            for (Path art : depRp.artifacts().getOrDefault(variant, List.of())) {
                                Path norm = art.toAbsolutePath().normalize();
                                if (seenCp.add(norm) && Files.exists(norm)) {
                                    cp.add(norm);
                                }
                            }
                        } else {
                            String matchedSs = matchVariantToSourceSet(variant, depRp.rawUnits());
                            if (matchedSs != null) {
                                depSet.add(depProj + "/" + matchedSs);
                            }
                        }
                    }
                }

                List<Path> ap = uo.stringList("annotationProcessorPath").stream().map(Path::of).toList();
                List<String> deps = List.copyOf(depSet);

                units.add(new UnitModel(
                        unitId,
                        rp.projectPath(),
                        ss,
                        rp.projectDir(),
                        rp.buildDir(),
                        isTest,
                        rp.isLibrary(),
                        javaDirs,
                        genDirs,
                        otherDirs,
                        resDirs,
                        cp,
                        ap,
                        deps,
                        uo.intOrNull("release"),
                        uo.string("sourceCompatibility"),
                        uo.string("targetCompatibility"),
                        uo.string("encoding"),
                        uo.stringList("compilerArgs"),
                        rp.jdkVersion(),
                        rp.jdkHome()
                ));
            }
        }

        units.sort(Comparator.comparing(UnitModel::unitId));
        return new BuildModel(
                buildRoot,
                units,
                excluded,
                usedByExcluded,
                List.copyOf(mainClasses),
                List.copyOf(manifestClasses),
                notes
        );
    }

    private static boolean isProjectExcluded(String projectPath, Set<String> excludedPatterns) {
        for (String pat : excludedPatterns) {
            String normalized = pat.startsWith(":") ? pat : ":" + pat;
            if (projectPath.equals(normalized) || projectPath.startsWith(normalized + ":")) {
                return true;
            }
        }
        return false;
    }

    private static String matchVariantToSourceSet(String variant, List<Json.Obj> rawUnits) {
        String lowerVariant = variant.toLowerCase(java.util.Locale.ROOT);
        String best = null;
        for (Json.Obj u : rawUnits) {
            String ss = u.string("sourceSet");
            if (ss == null || ss.equals("main")) continue;
            String lowerSs = ss.toLowerCase(java.util.Locale.ROOT);
            if (lowerVariant.equals(lowerSs)
                    || lowerVariant.startsWith(lowerSs)
                    || lowerVariant.contains(lowerSs + "elements")
                    || lowerVariant.contains(lowerSs + "artifacts")) {
                if (best == null || ss.length() > best.length()) {
                    best = ss;
                }
            }
        }
        return best;
    }

    private static boolean isTestSourceSet(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("test")
                || lower.equals("androidtest")
                || lower.equals("testfixtures")
                || lower.endsWith("test")
                || lower.endsWith("tests")
                || lower.contains("test");
    }

    private static boolean isUnderAny(Path p, Set<Path> roots) {
        for (Path r : roots) {
            if (p.startsWith(r)) {
                return true;
            }
        }
        return false;
    }

    private static Path resolveGradleCommand(Path buildRoot) {
        if (!Files.isRegularFile(buildRoot.resolve("gradle/wrapper/gradle-wrapper.jar"))) {
            return null;
        }
        Path win = buildRoot.resolve("gradlew.bat");
        Path unix = buildRoot.resolve("gradlew");
        if (isWindows() && Files.isRegularFile(win)) {
            return win;
        }
        if (!isWindows() && Files.isRegularFile(unix) && Files.isExecutable(unix)) {
            return unix;
        }
        return null;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static void deleteRecursively(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
