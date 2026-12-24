package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Parses Gradle model JSON files written by {@code jakiri-model.init.gradle} into a normalized
 * {@link BuildModel}, resolving project exclusions and cross-project consumable variants.
 */
@UtilityClass
final class GradleModelParser {
    private static final int MODEL_FORMAT_VERSION = 2;

    record LoadedModel(BuildModel model, boolean cacheable) {}

    private record RawProject(
            String projectPath,
            Path buildDir,
            boolean isLibrary,
            List<String> mainClasses,
            List<String> manifestClasses,
            List<String> projectDependencies,
            List<String> exposedProjects,
            Map<String, List<Path>> artifacts,
            List<Json.Obj> rawUnits) {}

    private record ParsedProjects(Map<String, RawProject> byPath, boolean cacheable) {}

    static LoadedModel readModelDir(Path buildRoot, Path modelDir, Set<String> excludedProjects) {
        var files = listModelFiles(modelDir);
        var parsed = parseRawProjects(files);

        var projects = parsed.byPath();
        var excluded = computeExcludedProjects(projects.keySet(), excludedProjects);
        var usedByExcluded = computeUsedByExcluded(projects, excluded);
        var published = computePublishedProjects(projects);
        var analyzedBuildDirs = collectAnalyzedBuildDirs(projects, excluded);

        var units = new ArrayList<UnitModel>();
        var mainClasses = new TreeSet<String>();
        var manifestClasses = new TreeSet<String>();

        for (var rp : projects.values()) {
            if (excluded.contains(rp.projectPath())) {
                continue;
            }
            mainClasses.addAll(rp.mainClasses());
            manifestClasses.addAll(rp.manifestClasses());

            for (var uo : rp.rawUnits()) {
                units.add(buildUnitModel(
                        rp, uo, published.contains(rp.projectPath()), projects, excluded, analyzedBuildDirs));
            }
        }

        units.sort(Comparator.comparing(UnitModel::unitId));
        var model = new BuildModel(
                buildRoot, units, usedByExcluded, List.copyOf(mainClasses), List.copyOf(manifestClasses));
        return new LoadedModel(model, parsed.cacheable());
    }

    static @Nullable BuildModel tryReadCachedModelDir(Path buildRoot, Path cacheDir, Set<String> excludedProjects) {
        try {
            var loaded = readModelDir(buildRoot, cacheDir, excludedProjects);
            if (!loaded.cacheable() || !areCachedPathsValid(loaded.model())) {
                return null;
            }
            return loaded.model();
        } catch (ToolError ignored) {
            return null;
        }
    }

    private static boolean areCachedPathsValid(BuildModel model) {
        for (var unit : model.units()) {
            for (var cp : unit.classpath()) {
                if (!Files.exists(cp)) {
                    return false;
                }
            }
            for (var ap : unit.annotationProcessorPath()) {
                if (ap.toString().endsWith(".jar") && !Files.exists(ap)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static List<Path> listModelFiles(Path modelDir) {
        if (!Files.isDirectory(modelDir)) {
            throw new ToolError("Gradle model directory does not exist: " + modelDir);
        }
        List<Path> files;
        try (var s = Files.list(modelDir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new ToolError("cannot read model directory " + modelDir + ": " + e.getMessage(), e);
        }
        if (files.isEmpty()) {
            throw new ToolError("Gradle produced no jakiri model files in " + modelDir);
        }
        return files;
    }

    private static ParsedProjects parseRawProjects(List<Path> files) {
        var cacheable = true;
        var projects = new TreeMap<String, RawProject>();
        for (var f : files) {
            try {
                var obj = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
                validateModelHeader(obj, f);
                if (obj.boolOr("hasSourceGenTaskDeps", true)) {
                    cacheable = false;
                }
                var rp = parseRawProject(obj);
                projects.put(rp.projectPath(), rp);
            } catch (IOException | IllegalArgumentException e) {
                throw new ToolError("invalid model file " + f.getFileName() + ": " + e.getMessage(), e);
            }
        }
        return new ParsedProjects(projects, cacheable);
    }

    private static void validateModelHeader(Json.Obj obj, Path file) {
        var fmt = obj.intOr("formatVersion", -1);
        if (fmt != MODEL_FORMAT_VERSION) {
            throw new ToolError("stale Gradle model format version " + fmt + " in " + file.getFileName() + " (expected "
                    + MODEL_FORMAT_VERSION + ")");
        }
        var ver = obj.string("jakiriVersion");
        if (ver != null && !ver.equals(Version.CURRENT)) {
            throw new ToolError(
                    "stale Gradle model written by jakiri " + ver + " (current is " + Version.CURRENT + ")");
        }
    }

    private static RawProject parseRawProject(Json.Obj obj) {
        var projectPath = obj.requireString("projectPath");
        var buildDir = Path.of(obj.requireString("buildDir"));
        var isLibrary = obj.boolOr("isLibrary", false);
        var mainClasses = obj.stringList("mainClasses");
        var manifestClasses = obj.stringList("manifestClasses");
        var artifacts = new TreeMap<String, List<Path>>();
        var artsObj = obj.object("artifacts");
        if (artsObj != null) {
            for (var k : artsObj.fields().keySet()) {
                artifacts.put(k, artsObj.stringList(k).stream().map(Path::of).toList());
            }
        }
        var rawUnits = new ArrayList<Json.Obj>();
        for (var u : obj.array("units").items()) {
            if (u instanceof Json.Obj uo) {
                rawUnits.add(uo);
            }
        }
        return new RawProject(
                projectPath,
                buildDir,
                isLibrary,
                mainClasses,
                manifestClasses,
                obj.stringList("projectDependencies"),
                obj.stringList("exposedProjects"),
                artifacts,
                rawUnits);
    }

    private static Set<String> computeExcludedProjects(Set<String> allProjects, Set<String> excludedPatterns) {
        var excluded = new TreeSet<String>();
        for (var projPath : allProjects) {
            if (isProjectExcluded(projPath, excludedPatterns)) {
                excluded.add(projPath);
            }
        }
        return excluded;
    }

    private static Set<String> computeUsedByExcluded(Map<String, RawProject> projects, Set<String> excluded) {
        var usedByExcluded = new TreeSet<String>();
        if (excluded.isEmpty()) {
            return usedByExcluded;
        }
        var projectDeps = new TreeMap<String, Set<String>>();
        for (var rp : projects.values()) {
            var deps = new TreeSet<String>();
            rp.projectDependencies().stream()
                    .filter(d -> !d.equals(rp.projectPath()))
                    .forEach(deps::add);
            for (var uo : rp.rawUnits()) {
                for (var depUnit : uo.stringList("dependencies")) {
                    var slash = depUnit.lastIndexOf('/');
                    if (slash > 0) {
                        var depProj = depUnit.substring(0, slash);
                        if (!depProj.equals(rp.projectPath())) {
                            deps.add(depProj);
                        }
                    }
                }
            }
            projectDeps.put(rp.projectPath(), deps);
        }

        var stack = new ArrayDeque<>(excluded);
        while (!stack.isEmpty()) {
            var cur = stack.pop();
            for (var dep : projectDeps.getOrDefault(cur, Set.of())) {
                if (!excluded.contains(dep) && usedByExcluded.add(dep)) {
                    stack.push(dep);
                }
            }
        }
        return usedByExcluded;
    }

    /** Projects whose public API code outside the build can use: the published ones, and those they expose. */
    private static Set<String> computePublishedProjects(Map<String, RawProject> projects) {
        var published = new TreeSet<String>();
        var pending = new ArrayDeque<RawProject>();
        projects.values().stream().filter(RawProject::isLibrary).forEach(pending::add);
        while (!pending.isEmpty()) {
            var project = pending.remove();
            if (published.add(project.projectPath())) {
                project.exposedProjects().stream()
                        .map(projects::get)
                        .filter(Objects::nonNull)
                        .forEach(pending::add);
            }
        }
        return published;
    }

    private static Set<Path> collectAnalyzedBuildDirs(Map<String, RawProject> projects, Set<String> excluded) {
        var analyzedBuildDirs = new TreeSet<Path>();
        for (var rp : projects.values()) {
            if (!excluded.contains(rp.projectPath())) {
                analyzedBuildDirs.add(rp.buildDir().toAbsolutePath().normalize());
            }
        }
        return analyzedBuildDirs;
    }

    private static UnitModel buildUnitModel(
            RawProject rp,
            Json.Obj uo,
            boolean isPublished,
            Map<String, RawProject> projects,
            Set<String> excluded,
            Set<Path> analyzedBuildDirs) {
        String ss;
        try {
            ss = uo.requireString("sourceSet");
        } catch (IllegalArgumentException e) {
            throw new ToolError("invalid unit in project " + rp.projectPath() + ": " + e.getMessage(), e);
        }

        var cp = new ArrayList<Path>();
        var seenCp = new TreeSet<Path>();
        for (var s : uo.stringList("classpath")) {
            var p = Path.of(s).toAbsolutePath().normalize();
            if (seenCp.add(p)) {
                cp.add(p);
            }
        }
        for (var s : uo.stringList("directClasspath")) {
            var p = Path.of(s).toAbsolutePath().normalize();
            if (isUnderAny(p, analyzedBuildDirs)
                    && p.toString().replace('\\', '/').contains("/classes/java/")) {
                continue;
            }
            if (seenCp.add(p) && Files.exists(p)) {
                cp.add(p);
            }
        }

        var depSet = new TreeSet<String>();
        for (var d : uo.stringList("dependencies")) {
            var slash = d.lastIndexOf('/');
            var p = slash > 0 ? d.substring(0, slash) : d;
            if (!excluded.contains(p)) {
                depSet.add(d);
            }
        }
        resolveProjectVariants(uo, projects, excluded, seenCp, cp, depSet);

        var ap = uo.stringList("annotationProcessorPath").stream().map(Path::of).toList();
        return UnitModel.builder()
                .unitId(rp.projectPath() + "/" + ss)
                .projectPath(rp.projectPath())
                .sourceSet(ss)
                .isTest(isTestSourceSet(ss))
                .isLibrary(isPublished)
                .javaDirs(uo.stringList("javaDirs").stream().map(Path::of).toList())
                .generatedDirs(
                        uo.stringList("generatedDirs").stream().map(Path::of).toList())
                .otherSourceDirs(
                        uo.stringList("otherSourceDirs").stream().map(Path::of).toList())
                .otherClassesDirs(
                        uo.stringList("otherClassesDirs").stream().map(Path::of).toList())
                .resourceDirs(
                        uo.stringList("resourceDirs").stream().map(Path::of).toList())
                .classpath(cp)
                .annotationProcessorPath(ap)
                .dependencies(List.copyOf(depSet))
                .externalArtifacts(uo.stringList("externalArtifacts"))
                .testSelections(uo.stringList("testSelections"))
                .release(uo.intOrNull("release"))
                .sourceCompatibility(uo.string("sourceCompatibility"))
                .targetCompatibility(uo.string("targetCompatibility"))
                .encoding(uo.string("encoding"))
                .compilerArgs(uo.stringList("compilerArgs"))
                .build();
    }

    /**
     * For dependencies on excluded projects, adds their consumable variant jars; for analyzed
     * projects, also resolves custom source-set variants (e.g. {@code testArtifacts -> test},
     * {@code processStarterApiElements -> processStarter}).
     */
    private static void resolveProjectVariants(
            Json.Obj uo,
            Map<String, RawProject> projects,
            Set<String> excluded,
            Set<Path> seenCp,
            List<Path> cp,
            Set<String> depSet) {
        for (var pv : uo.array("projectVariants").items()) {
            if (!(pv instanceof Json.Obj pvo)) {
                continue;
            }
            var depProj = pvo.string("project");
            var variant = pvo.string("variant");
            if (depProj == null || variant == null) {
                continue;
            }
            var depRp = projects.get(depProj);
            if (depRp == null) {
                continue;
            }
            if (excluded.contains(depProj)) {
                for (var art : depRp.artifacts().getOrDefault(variant, List.of())) {
                    var norm = art.toAbsolutePath().normalize();
                    if (seenCp.add(norm) && Files.exists(norm)) {
                        cp.add(norm);
                    }
                }
            } else {
                var matchedSs = matchVariantToSourceSet(variant, depRp.rawUnits());
                if (matchedSs != null) {
                    depSet.add(depProj + "/" + matchedSs);
                }
            }
        }
    }

    private static boolean isProjectExcluded(String projectPath, Set<String> excludedPatterns) {
        for (var pat : excludedPatterns) {
            var normalized = pat.startsWith(":") ? pat : ":" + pat;
            if (projectPath.equals(normalized) || projectPath.startsWith(normalized + ":")) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String matchVariantToSourceSet(String variant, List<Json.Obj> rawUnits) {
        var lowerVariant = variant.toLowerCase(Locale.ROOT);
        String best = null;
        for (var u : rawUnits) {
            var ss = u.string("sourceSet");
            if (ss == null || ss.equals("main")) {
                continue;
            }
            var lowerSs = ss.toLowerCase(Locale.ROOT);
            if (lowerVariant.startsWith(lowerSs)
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
        var lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("test")
                || lower.contains("jmh")
                || lower.contains("jcstress")
                || lower.equals("benchmark")
                || lower.equals("benchmarks")
                || lower.contains("gatling")
                || lower.contains("fuzz");
    }

    private static boolean isUnderAny(Path p, Set<Path> roots) {
        for (var r : roots) {
            if (p.startsWith(r)) {
                return true;
            }
        }
        return false;
    }
}
