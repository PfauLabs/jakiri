package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.MavenEffectivePomParser.RawModule;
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
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipFile;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Combines parsed Maven effective POMs and {@code dependency:tree} TGF graphs into a normalized
 * {@link BuildModel}, resolving reactor edges, classpaths, Maven 4 processor dependency types,
 * multi-release source units, and module exclusions.
 */
@UtilityClass
final class MavenModelParser {
    private static final String PROCESSOR_SERVICE_ENTRY = "META-INF/services/javax.annotation.processing.Processor";

    private static final Set<String> JAR_LIKE_TYPES = Set.of(
            "jar",
            "bundle",
            "eclipse-plugin",
            "maven-plugin",
            "classpath-jar",
            "module-jar",
            "test-jar",
            "ejb",
            "ejb-client",
            "classpath-processor");

    private static final Set<String> PROCESSOR_TYPES = Set.of("processor", "classpath-processor", "modular-processor");
    private static final Set<String> NON_JAVA_LANGUAGES = Set.of("kotlin", "groovy", "scala");
    private static final Set<String> MAIN_SCOPES = Set.of("compile", "provided", "system");
    private static final Set<String> TEST_SCOPES = Set.of("compile", "provided", "runtime", "test", "system");

    record Coord(
            String groupId,
            String artifactId,
            String type,
            @Nullable String classifier,
            String version) {
        String ga() {
            return groupId + ":" + artifactId;
        }

        String gav() {
            return groupId + ":" + artifactId + ":" + version;
        }

        String artifactSpec() {
            var ext = fileExtension();
            return classifier != null && !classifier.isEmpty()
                    ? groupId + ":" + artifactId + ":" + version + ":" + ext + ":" + classifier
                    : groupId + ":" + artifactId + ":" + version + ":" + ext;
        }

        String fileExtension() {
            if (type.equals("war") || type.equals("ear") || type.equals("pom") || type.equals("zip")) {
                return type;
            }
            return "jar";
        }

        @Nullable String effectiveClassifier() {
            if (classifier != null && !classifier.isEmpty()) {
                return classifier;
            }
            if (type.equals("test-jar")) {
                return "tests";
            }
            if (type.equals("ejb-client")) {
                return "client";
            }
            return null;
        }

        boolean isTestJar() {
            return type.equals("test-jar") || Objects.equals(classifier, "tests");
        }

        Path resolveIn(Path localRepo) {
            var dir = localRepo;
            for (var seg : groupId.split("\\.", -1)) {
                if (!seg.isEmpty()) {
                    dir = dir.resolve(seg);
                }
            }
            dir = dir.resolve(artifactId).resolve(version);
            var cls = effectiveClassifier();
            var fileName = cls != null
                    ? artifactId + "-" + version + "-" + cls + "." + fileExtension()
                    : artifactId + "-" + version + "." + fileExtension();
            return dir.resolve(fileName);
        }
    }

    record TreeDep(Coord coord, String scope, boolean optional) {}

    record ParsedResult(BuildModel model, List<Coord> missingExternalDeps, List<Coord> missingApDeps) {}

    private record ResolvedUnitDeps(
            List<Path> classpath, List<Path> apPath, List<String> reactorDeps, List<String> externalArtifacts) {}

    static ParsedResult parse(
            Path buildRoot, String effectivePomXml, String treeTgf, Path localRepo, Set<String> excludedPatterns) {
        var canonicalRoot = GradleModelCache.canonicalize(buildRoot);
        var modules = MavenEffectivePomParser.parseEffectivePom(canonicalRoot, effectivePomXml);
        var treeByGa = parseDependencyTrees(treeTgf);

        var modulesByGa = new TreeMap<String, RawModule>();
        var modulesByPath = new TreeMap<String, RawModule>();
        for (var m : modules) {
            modulesByGa.put(m.ga(), m);
            modulesByPath.put(m.projectPath(), m);
        }

        var excluded = computeExcludedModules(modules, excludedPatterns);
        var usedByExcluded = computeUsedByExcluded(modulesByGa, modulesByPath, treeByGa, excluded);

        var units = new ArrayList<UnitModel>();
        var mainClasses = new TreeSet<String>();
        var missingExternal = new TreeMap<String, Coord>();
        var missingAp = new TreeMap<String, Coord>();
        var processorJarCache = new TreeMap<Path, Boolean>();

        for (var mod : modulesByPath.values()) {
            if (excluded.contains(mod.projectPath())) {
                continue;
            }
            mainClasses.addAll(mod.mainClasses());
            if (mod.packaging().equals("pom")) {
                continue;
            }
            buildModuleUnits(
                    mod,
                    modulesByGa,
                    excluded,
                    treeByGa.getOrDefault(mod.ga(), List.of()),
                    localRepo,
                    processorJarCache,
                    missingExternal,
                    missingAp,
                    units);
        }

        units.sort(Comparator.comparing(UnitModel::unitId));
        var model = new BuildModel(buildRoot, units, usedByExcluded, List.copyOf(mainClasses), List.of());
        return new ParsedResult(model, List.copyOf(missingExternal.values()), List.copyOf(missingAp.values()));
    }

    static Map<String, List<TreeDep>> parseDependencyTrees(String tgf) {
        var result = new TreeMap<String, List<TreeDep>>();
        var inNodes = true;
        String currentModuleGa = null;
        var currentDeps = new ArrayList<TreeDep>();

        for (var rawLine : tgf.split("\\R", -1)) {
            var line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("#")) {
                inNodes = false;
                continue;
            }
            var space = line.indexOf(' ');
            if (space <= 0) {
                continue;
            }
            var label = line.substring(space + 1).trim();
            if (!inNodes) {
                // Edge lines look like `<fromId> <toId> <scope>` (no colons); a new module section starts
                // with a node line containing `:` (groupId:artifactId:type:version).
                if (!label.contains(":")) {
                    continue;
                }
                inNodes = true;
            }
            var optional = false;
            var paren = label.indexOf(" (");
            if (paren > 0) {
                optional = label.substring(paren).contains("optional");
                label = label.substring(0, paren).trim();
            }
            var parts = label.split(":", -1);
            if (parts.length == 4) {
                currentModuleGa = parts[0] + ":" + parts[1];
                currentDeps = new ArrayList<>();
                result.put(currentModuleGa, currentDeps);
            } else if (parts.length == 5 && currentModuleGa != null) {
                currentDeps.add(
                        new TreeDep(new Coord(parts[0], parts[1], parts[2], null, parts[3]), parts[4], optional));
            } else if (parts.length == 6 && currentModuleGa != null) {
                currentDeps.add(
                        new TreeDep(new Coord(parts[0], parts[1], parts[2], parts[3], parts[4]), parts[5], optional));
            }
        }
        return result;
    }

    private static Set<String> computeExcludedModules(List<RawModule> modules, Set<String> excludedPatterns) {
        var excluded = new TreeSet<String>();
        for (var mod : modules) {
            for (var pat : excludedPatterns) {
                var trimmed = pat.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                var normalized = trimmed.startsWith(":") ? trimmed : ":" + trimmed;
                if (mod.projectPath().equals(normalized)
                        || mod.projectPath().startsWith(normalized + ":")
                        || mod.artifactId().equals(trimmed)) {
                    excluded.add(mod.projectPath());
                    break;
                }
            }
        }
        return excluded;
    }

    private static Set<String> computeUsedByExcluded(
            Map<String, RawModule> modulesByGa,
            Map<String, RawModule> modulesByPath,
            Map<String, List<TreeDep>> treeByGa,
            Set<String> excluded) {
        var usedByExcluded = new TreeSet<String>();
        if (excluded.isEmpty()) {
            return usedByExcluded;
        }
        var depsByPath = new TreeMap<String, Set<String>>();
        for (var mod : modulesByPath.values()) {
            var deps = new TreeSet<String>();
            for (var td : treeByGa.getOrDefault(mod.ga(), List.of())) {
                var target = modulesByGa.get(td.coord().ga());
                if (target != null && !target.projectPath().equals(mod.projectPath())) {
                    deps.add(target.projectPath());
                }
            }
            depsByPath.put(mod.projectPath(), deps);
        }
        var stack = new ArrayDeque<>(excluded);
        while (!stack.isEmpty()) {
            var cur = stack.pop();
            for (var dep : depsByPath.getOrDefault(cur, Set.of())) {
                if (!excluded.contains(dep) && usedByExcluded.add(dep)) {
                    stack.push(dep);
                }
            }
        }
        return usedByExcluded;
    }

    private static void buildModuleUnits(
            RawModule mod,
            Map<String, RawModule> modulesByGa,
            Set<String> excluded,
            List<TreeDep> treeDeps,
            Path localRepo,
            Map<Path, Boolean> processorJarCache,
            Map<String, Coord> missingExternal,
            Map<String, Coord> missingAp,
            List<UnitModel> outUnits) {
        var mainJava = new TreeSet<Path>();
        var mainGen = new TreeSet<Path>();
        var mainOther = new TreeSet<Path>();
        var testJava = new TreeSet<Path>();
        var testGen = new TreeSet<Path>();
        var testOther = new TreeSet<Path>();
        var mrMainDirs = new TreeMap<Integer, Set<Path>>();

        for (var sr : mod.sourceRoots()) {
            var isMain = sr.scope().equals("main");
            if (sr.lang().equals("java")) {
                if (isMain && sr.targetVersion() != null) {
                    mrMainDirs
                            .computeIfAbsent(sr.targetVersion(), k -> new TreeSet<>())
                            .add(sr.dir());
                } else if (isMain) {
                    mainJava.add(sr.dir());
                } else if (sr.scope().equals("test")) {
                    testJava.add(sr.dir());
                }
            } else if (sr.lang().equals("generated-java")) {
                if (isMain) {
                    mainGen.add(sr.dir());
                } else if (sr.scope().equals("test")) {
                    testGen.add(sr.dir());
                }
            } else if (NON_JAVA_LANGUAGES.contains(sr.lang())) {
                if (isMain) {
                    mainOther.add(sr.dir());
                } else if (sr.scope().equals("test")) {
                    testOther.add(sr.dir());
                }
            }
        }

        var hasMainSources = hasAnyJavaOrSibling(mainJava, mainGen, mainOther);
        var hasTestSources = hasAnyJavaOrSibling(testJava, testGen, testOther);

        if (hasMainSources || !mrMainDirs.isEmpty()) {
            var mainDeps = resolveUnitDeps(
                    mod,
                    modulesByGa,
                    excluded,
                    treeDeps,
                    MAIN_SCOPES,
                    mod.compiler().mainApPaths(),
                    mod.compiler().proc(),
                    localRepo,
                    processorJarCache,
                    missingExternal,
                    missingAp);
            var otherClasses =
                    !mainOther.isEmpty() && Files.isDirectory(mod.buildDir().resolve("classes"))
                            ? List.of(mod.buildDir().resolve("classes"))
                            : List.<Path>of();
            outUnits.add(UnitModel.builder()
                    .unitId(mod.projectPath() + "/main")
                    .projectPath(mod.projectPath())
                    .sourceSet("main")
                    .isTest(false)
                    .isLibrary(mod.isLibrary())
                    .javaDirs(List.copyOf(mainJava))
                    .generatedDirs(List.copyOf(mainGen))
                    .otherSourceDirs(List.copyOf(mainOther))
                    .otherClassesDirs(otherClasses)
                    .resourceDirs(mod.mainResourceDirs())
                    .classpath(mainDeps.classpath())
                    .annotationProcessorPath(mainDeps.apPath())
                    .dependencies(mainDeps.reactorDeps())
                    .externalArtifacts(mainDeps.externalArtifacts())
                    .release(mod.compiler().release())
                    .sourceCompatibility(mod.compiler().source())
                    .targetCompatibility(mod.compiler().target())
                    .encoding(mod.compiler().encoding())
                    .compilerArgs(mod.compiler().mainArgs())
                    .build());

            for (var mrEntry : mrMainDirs.entrySet()) {
                if (!hasAnyJavaOrSibling(mrEntry.getValue(), Set.of(), Set.of())) {
                    continue;
                }
                var mrDeps = new TreeSet<>(mainDeps.reactorDeps());
                mrDeps.add(mod.projectPath() + "/main");
                outUnits.add(UnitModel.builder()
                        .unitId(mod.projectPath() + "/java" + mrEntry.getKey())
                        .projectPath(mod.projectPath())
                        .sourceSet("java" + mrEntry.getKey())
                        .isTest(false)
                        .isLibrary(mod.isLibrary())
                        .javaDirs(List.copyOf(mrEntry.getValue()))
                        .resourceDirs(List.of())
                        .classpath(mainDeps.classpath())
                        .annotationProcessorPath(mainDeps.apPath())
                        .dependencies(List.copyOf(mrDeps))
                        .externalArtifacts(mainDeps.externalArtifacts())
                        .release(mrEntry.getKey())
                        .encoding(mod.compiler().encoding())
                        .compilerArgs(mod.compiler().mainArgs())
                        .build());
            }
        }

        if (hasTestSources) {
            var testDeps = resolveUnitDeps(
                    mod,
                    modulesByGa,
                    excluded,
                    treeDeps,
                    TEST_SCOPES,
                    mod.compiler().testApPaths(),
                    mod.compiler().proc(),
                    localRepo,
                    processorJarCache,
                    missingExternal,
                    missingAp);
            var reactorDeps = new TreeSet<>(testDeps.reactorDeps());
            if (hasMainSources || !mrMainDirs.isEmpty()) {
                reactorDeps.add(mod.projectPath() + "/main");
            }
            var otherClasses =
                    !testOther.isEmpty() && Files.isDirectory(mod.buildDir().resolve("test-classes"))
                            ? List.of(mod.buildDir().resolve("test-classes"))
                            : List.<Path>of();
            outUnits.add(UnitModel.builder()
                    .unitId(mod.projectPath() + "/test")
                    .projectPath(mod.projectPath())
                    .sourceSet("test")
                    .isTest(true)
                    .isLibrary(mod.isLibrary())
                    .javaDirs(List.copyOf(testJava))
                    .generatedDirs(List.copyOf(testGen))
                    .otherSourceDirs(List.copyOf(testOther))
                    .otherClassesDirs(otherClasses)
                    .resourceDirs(mod.testResourceDirs())
                    .classpath(testDeps.classpath())
                    .annotationProcessorPath(testDeps.apPath())
                    .dependencies(List.copyOf(reactorDeps))
                    .externalArtifacts(testDeps.externalArtifacts())
                    .release(mod.compiler().testRelease())
                    .sourceCompatibility(mod.compiler().testSource())
                    .targetCompatibility(mod.compiler().testTarget())
                    .encoding(mod.compiler().encoding())
                    .compilerArgs(mod.compiler().testArgs())
                    .build());
        }
    }

    private static ResolvedUnitDeps resolveUnitDeps(
            RawModule mod,
            Map<String, RawModule> modulesByGa,
            Set<String> excluded,
            List<TreeDep> treeDeps,
            Set<String> allowedScopes,
            List<Coord> explicitApCoords,
            @Nullable String procMode,
            Path localRepo,
            Map<Path, Boolean> processorJarCache,
            Map<String, Coord> missingExternal,
            Map<String, Coord> missingAp) {
        var cp = new TreeSet<Path>();
        var ap = new TreeSet<Path>();
        var reactorDeps = new TreeSet<String>();
        var externalArtifacts = new TreeSet<String>();

        for (var td : treeDeps) {
            if (!allowedScopes.contains(td.scope())) {
                continue;
            }
            var coord = td.coord();
            var reactorMod = modulesByGa.get(coord.ga());
            if (reactorMod != null) {
                if (reactorMod.projectPath().equals(mod.projectPath())) {
                    continue;
                }
                if (excluded.contains(reactorMod.projectPath())) {
                    var excludedJar = locateExcludedModuleArtifact(reactorMod, coord, localRepo);
                    if (excludedJar != null) {
                        cp.add(excludedJar);
                    }
                } else {
                    reactorDeps.add(reactorMod.projectPath() + (coord.isTestJar() ? "/test" : "/main"));
                }
                continue;
            }

            externalArtifacts.add(coord.gav());

            Path resolved = null;
            if (td.scope().equals("system")) {
                resolved = mod.systemPaths().get(coord.ga());
            } else if (JAR_LIKE_TYPES.contains(coord.type()) || PROCESSOR_TYPES.contains(coord.type())) {
                resolved = coord.resolveIn(localRepo);
                if (!Files.isRegularFile(resolved) && !td.optional()) {
                    missingExternal.put(coord.artifactSpec(), coord);
                }
            }
            if (resolved == null) {
                continue;
            }
            if (PROCESSOR_TYPES.contains(coord.type())) {
                if (!"none".equalsIgnoreCase(procMode)) {
                    ap.add(resolved);
                }
                if (coord.type().equals("classpath-processor")
                        || coord.groupId().equals("org.projectlombok")) {
                    cp.add(resolved);
                }
            } else if (JAR_LIKE_TYPES.contains(coord.type())) {
                cp.add(resolved);
            }
        }

        if (!"none".equalsIgnoreCase(procMode)) {
            if (!explicitApCoords.isEmpty()) {
                for (var apCoord : explicitApCoords) {
                    externalArtifacts.add(apCoord.gav());
                    var jar = apCoord.resolveIn(localRepo);
                    if (!Files.isRegularFile(jar)) {
                        missingAp.put(apCoord.artifactSpec(), apCoord);
                    }
                    ap.add(jar);
                }
            } else if (ap.isEmpty()) {
                for (var jar : cp) {
                    if (isAnnotationProcessorJar(jar, processorJarCache)) {
                        ap.add(jar);
                    }
                }
            }
        }

        return new ResolvedUnitDeps(
                List.copyOf(cp), List.copyOf(ap), List.copyOf(reactorDeps), List.copyOf(externalArtifacts));
    }

    private static @Nullable Path locateExcludedModuleArtifact(RawModule mod, Coord coord, Path localRepo) {
        var isTestJar = coord.isTestJar();
        if (mod.finalName() != null) {
            var suffix = isTestJar ? "-tests.jar" : ".jar";
            var inTarget = mod.buildDir().resolve(mod.finalName() + suffix);
            if (Files.isRegularFile(inTarget)) {
                return inTarget;
            }
        }
        var classesDir = mod.buildDir().resolve(isTestJar ? "test-classes" : "classes");
        if (Files.isDirectory(classesDir)) {
            return classesDir;
        }
        var inRepo = coord.resolveIn(localRepo);
        return Files.isRegularFile(inRepo) ? inRepo : null;
    }

    private static boolean isAnnotationProcessorJar(Path jar, Map<Path, Boolean> cache) {
        var cached = cache.get(jar);
        if (cached != null) {
            return cached;
        }
        var result = false;
        if (Files.isRegularFile(jar) && jar.getFileName().toString().endsWith(".jar")) {
            try (var zf = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
                result = zf.getEntry(PROCESSOR_SERVICE_ENTRY) != null;
            } catch (IOException ignored) {
                result = false;
            }
        }
        cache.put(jar, result);
        return result;
    }

    private static boolean hasAnyJavaOrSibling(Set<Path> javaDirs, Set<Path> genDirs, Set<Path> otherDirs) {
        for (var d : javaDirs) {
            if (containsSourceFiles(d)) {
                return true;
            }
        }
        for (var d : genDirs) {
            if (containsSourceFiles(d)) {
                return true;
            }
        }
        for (var d : otherDirs) {
            if (containsSourceFiles(d)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsSourceFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (var stream = Files.walk(dir)) {
            return stream.anyMatch(p -> {
                if (!Files.isRegularFile(p)) {
                    return false;
                }
                var name = p.getFileName().toString();
                return name.endsWith(".java")
                        || name.endsWith(".kt")
                        || name.endsWith(".groovy")
                        || name.endsWith(".scala");
            });
        } catch (IOException ignored) {
            return false;
        }
    }
}
