package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.maven.MavenPluginModels.CompileOverlay;
import io.pfaulabs.jakiri.maven.MavenPluginModels.CompilerConfig;
import io.pfaulabs.jakiri.maven.MavenPluginModels.Coord;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedOverlay;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedUnitDeps;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipFile;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Extracts compiler settings, annotation processor paths, entry points, library classification,
 * and source directories from normalized Maven plugin metadata.
 */
@UtilityClass
public final class MavenMetadataExtractor {
    private static final String PROCESSOR_SERVICE_ENTRY = "META-INF/services/javax.annotation.processing.Processor";

    public static final Set<String> NON_JAVA_LANGUAGES = Set.of("kotlin", "groovy", "scala");

    private static final List<String> CENTRAL_PUBLISHING_PLUGINS =
            List.of("central-publishing-maven-plugin", "nexus-staging-maven-plugin");

    private static final Set<String> PUBLISHING_PLUGINS = Set.of(
            "org.sonatype.central:central-publishing-maven-plugin",
            "org.sonatype.plugins:nexus-staging-maven-plugin",
            "org.apache.maven.plugins:maven-gpg-plugin",
            "org.apache.maven.plugins:maven-plugin-plugin",
            "org.apache.felix:maven-bundle-plugin",
            "biz.aQute.bnd:bnd-maven-plugin");

    public static Path resolveBuildDir(Path baseDir, @Nullable String configuredDir) {
        if (configuredDir != null && !configuredDir.isBlank()) {
            return baseDir.resolve(configuredDir).toAbsolutePath().normalize();
        }
        return baseDir.resolve("target");
    }

    public static String toProjectPath(Path canonicalRoot, Path canonicalBaseDir, String artifactId) {
        if (canonicalBaseDir.equals(canonicalRoot)) {
            return ":";
        }
        if (canonicalBaseDir.startsWith(canonicalRoot)) {
            var rel = canonicalRoot.relativize(canonicalBaseDir).toString().replace('\\', '/');
            return ":" + rel.replace('/', ':');
        }
        return ":" + artifactId;
    }

    public static CompilerConfig parseCompilerConfig(
            Map<String, PluginData> plugins, Map<String, String> props, Map<String, String> managedVersions) {
        var plugin = plugins.get("org.apache.maven.plugins:maven-compiler-plugin");
        var topCfg = plugin != null ? plugin.configuration() : null;
        var compileCfg = findExecutionConfig(plugin, "default-compile", "compile");
        var testCompileCfg = findExecutionConfig(plugin, "default-testCompile", "testCompile");

        var release = firstInt(
                childText(compileCfg, "release"), childText(topCfg, "release"), props.get("maven.compiler.release"));
        var source = firstNonBlank(
                childText(compileCfg, "source"), childText(topCfg, "source"), props.get("maven.compiler.source"));
        var target = firstNonBlank(
                childText(compileCfg, "target"), childText(topCfg, "target"), props.get("maven.compiler.target"));

        var testRelease = firstInt(
                childText(testCompileCfg, "release"),
                childText(topCfg, "testRelease"),
                props.get("maven.compiler.testRelease"));
        if (testRelease == null) {
            testRelease = release;
        }
        var testSource = firstNonBlank(
                childText(testCompileCfg, "source"),
                childText(topCfg, "testSource"),
                props.get("maven.compiler.testSource"),
                source);
        var testTarget = firstNonBlank(
                childText(testCompileCfg, "target"),
                childText(topCfg, "testTarget"),
                props.get("maven.compiler.testTarget"),
                target);

        var encoding = firstNonBlank(
                childText(compileCfg, "encoding"),
                childText(topCfg, "encoding"),
                props.get("project.build.sourceEncoding"));
        var proc = firstNonBlank(
                childText(compileCfg, "proc"), childText(topCfg, "proc"), props.get("maven.compiler.proc"));

        var mainArgs = extractCompilerArgs(topCfg, compileCfg, props, false);
        var testArgs = extractCompilerArgs(topCfg, testCompileCfg, props, true);

        var topAps = extractAnnotationProcessorPaths(topCfg, managedVersions);
        var mainAps = extractAnnotationProcessorPaths(compileCfg, managedVersions);
        var testAps = extractAnnotationProcessorPaths(testCompileCfg, managedVersions);
        var effectiveMainAps = mainAps.isEmpty() ? topAps : mainAps;
        var effectiveTestAps = testAps.isEmpty() ? effectiveMainAps : testAps;

        return new CompilerConfig(
                release,
                source,
                target,
                testRelease,
                testSource,
                testTarget,
                encoding != null ? encoding : "UTF-8",
                proc,
                mainArgs,
                testArgs,
                effectiveMainAps,
                effectiveTestAps);
    }

    public static List<CompileOverlay> extractMainCompileOverlays(
            Map<String, PluginData> plugins, Map<String, String> props) {
        var plugin = plugins.get("org.apache.maven.plugins:maven-compiler-plugin");
        if (plugin == null) {
            return List.of();
        }
        var topCfg = plugin.configuration();
        var overlays = new ArrayList<CompileOverlay>();
        for (var exec : plugin.executions()) {
            if (!exec.goals().contains("compile")) {
                continue;
            }
            var cfg = exec.configuration();
            if (cfg == null) {
                continue;
            }
            var roots = extractCompileSourceRoots(cfg);
            if (roots.isEmpty()) {
                continue;
            }
            var execRelease = parseInteger(childText(cfg, "release"));
            var execSource = firstNonBlank(childText(cfg, "source"));
            var execTarget = firstNonBlank(childText(cfg, "target"));
            Integer release;
            String source;
            String target;
            if (execRelease != null) {
                release = execRelease;
                source = execSource;
                target = execTarget;
            } else if (execSource != null || execTarget != null) {
                release = null;
                source = firstNonBlank(execSource, childText(topCfg, "source"), props.get("maven.compiler.source"));
                target = firstNonBlank(execTarget, childText(topCfg, "target"), props.get("maven.compiler.target"));
            } else {
                release = firstInt(childText(topCfg, "release"), props.get("maven.compiler.release"));
                source = firstNonBlank(childText(topCfg, "source"), props.get("maven.compiler.source"));
                target = firstNonBlank(childText(topCfg, "target"), props.get("maven.compiler.target"));
            }
            var id = exec.id() != null && !exec.id().isBlank() ? exec.id().trim() : "overlay";
            var args = extractCompilerArgs(topCfg, cfg, props, false);
            overlays.add(new CompileOverlay(id, roots, release, source, target, args));
        }
        return List.copyOf(overlays);
    }

    public static List<ResolvedOverlay> resolveActiveOverlays(
            Path baseDir, List<CompileOverlay> overlays, Set<Path> excludedDirs) {
        if (overlays.isEmpty()) {
            return List.of();
        }
        var active = new ArrayList<ResolvedOverlay>();
        for (var overlay : overlays) {
            var dirs = resolveOverlaySourceDirs(baseDir, overlay.sourceRoots(), excludedDirs);
            if (!dirs.isEmpty() && containsAnySourceFile(dirs)) {
                active.add(new ResolvedOverlay(overlay, dirs));
            }
        }
        return List.copyOf(active);
    }

    public static List<UnitData> buildOverlayUnits(
            String projectPath,
            boolean hasMainUnit,
            List<ResolvedOverlay> activeOverlays,
            Set<String> usedSourceSets,
            ResolvedUnitDeps mainDeps,
            String encoding) {
        if (activeOverlays.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<UnitData>(activeOverlays.size());
        for (var active : activeOverlays) {
            var overlay = active.overlay();
            var sourceSet = allocateOverlaySourceSet(overlay, usedSourceSets);
            var overlayDeps = new TreeSet<>(mainDeps.reactorDeps());
            if (hasMainUnit) {
                overlayDeps.add(projectPath + "/main");
            }
            out.add(UnitData.builder()
                    .sourceSet(sourceSet)
                    .javaDirs(active.sourceDirs())
                    .generatedDirs(List.of())
                    .otherSourceDirs(List.of())
                    .otherClassesDirs(List.of())
                    .resourceDirs(List.of())
                    .classpath(mainDeps.classpath())
                    .annotationProcessorPath(mainDeps.apPath())
                    .dependencies(List.copyOf(overlayDeps))
                    .projectVariants(mainDeps.projectVariants())
                    .externalArtifacts(mainDeps.externalArtifacts())
                    .release(overlay.release())
                    .sourceCompatibility(overlay.source())
                    .targetCompatibility(overlay.target())
                    .encoding(encoding)
                    .compilerArgs(overlay.compilerArgs())
                    .build());
        }
        return List.copyOf(out);
    }

    public static List<String> extractMainClasses(Map<String, PluginData> plugins, Map<String, String> props) {
        var mainClasses = new TreeSet<String>();
        addIfNonBlank(mainClasses, props.get("start-class"));
        addIfNonBlank(mainClasses, props.get("exec.mainClass"));
        for (var coord : List.of(
                "org.springframework.boot:spring-boot-maven-plugin",
                "org.codehaus.mojo:exec-maven-plugin",
                "org.apache.maven.plugins:maven-shade-plugin")) {
            var p = plugins.get(coord);
            if (p != null) {
                addPluginConfigMainClass(p, mainClasses);
            }
        }
        for (var coord : List.of(
                "org.apache.maven.plugins:maven-jar-plugin", "org.apache.maven.plugins:maven-assembly-plugin")) {
            var p = plugins.get(coord);
            if (p != null) {
                addArchiveMainClass(p, mainClasses);
            }
        }
        return List.copyOf(mainClasses);
    }

    public static boolean detectIsLibrary(
            String packaging, Map<String, PluginData> plugins, boolean hasDistributionRepo) {
        if (packaging.equals("war") || packaging.equals("ear") || packaging.equals("pom")) {
            return false;
        }
        if (isExecutableSpringBoot(plugins)
                || plugins.containsKey("io.quarkus:quarkus-maven-plugin")
                || plugins.containsKey("io.quarkus.platform:quarkus-maven-plugin")
                || plugins.containsKey("io.micronaut.maven:micronaut-maven-plugin")) {
            return false;
        }
        var deployPlugin = plugins.get("org.apache.maven.plugins:maven-deploy-plugin");
        if (deployPlugin != null && "true".equalsIgnoreCase(childText(deployPlugin.configuration(), "skip"))) {
            return false;
        }
        if (packaging.equals("maven-plugin") || packaging.equals("bundle")) {
            return true;
        }
        for (var pub : PUBLISHING_PLUGINS) {
            if (plugins.containsKey(pub)) {
                return true;
            }
        }
        return hasDistributionRepo && !shipsRunnableJar(plugins);
    }

    /**
     * An application packed with its dependencies. Company poms give applications a repository to deploy to as well.
     * A main class elsewhere proves nothing: a library may have a command line or run a generator in its build.
     */
    private static boolean shipsRunnableJar(Map<String, PluginData> plugins) {
        var packers = new TreeMap<>(plugins);
        packers.keySet()
                .retainAll(Set.of(
                        "org.apache.maven.plugins:maven-shade-plugin",
                        "org.apache.maven.plugins:maven-assembly-plugin"));
        return !extractMainClasses(packers, Map.of()).isEmpty();
    }

    /** The usual setup of a library on Maven Central: a release profile holds the publishing plugin. */
    public static boolean isPublishedFromProfile(
            Path rootDir,
            Path moduleDir,
            String packaging,
            Map<String, PluginData> plugins,
            Map<String, String> props) {
        var deploy = plugins.get("org.apache.maven.plugins:maven-deploy-plugin");
        var skipsDeploy = Boolean.parseBoolean(props.get("maven.deploy.skip"))
                || (deploy != null && Boolean.parseBoolean(childText(deploy.configuration(), "skip")));
        return (packaging.equals("jar") || packaging.equals("bundle"))
                && !shipsRunnableJar(plugins)
                && !skipsDeploy
                && PomProfiles.mention(rootDir, moduleDir, CENTRAL_PUBLISHING_PLUGINS);
    }

    /** Whether whoever depends on a module also gets its dependency of this scope, by itself or inside the jar. */
    public static boolean isExposingScope(@Nullable String scope) {
        return scope == null
                || Set.of("", "compile", "provided", "compile-only").contains(scope);
    }

    public static boolean isSkippedApDir(Path dir, boolean skipApGen) {
        if (!skipApGen) {
            return false;
        }
        var name = dir.getFileName() != null ? dir.getFileName().toString() : "";
        return name.equals("annotations") || name.equals("test-annotations");
    }

    public static List<Path> collectGeneratedDirs(Path generatedBase, boolean skipApGeneratedDirs) {
        if (!Files.isDirectory(generatedBase)) {
            return List.of();
        }
        var result = new ArrayList<Path>();
        try (var stream = Files.list(generatedBase)) {
            for (var dir : stream.filter(Files::isDirectory).sorted().toList()) {
                if (isSkippedApDir(dir, skipApGeneratedDirs)) {
                    continue;
                }
                result.add(dir.toAbsolutePath().normalize());
            }
        } catch (IOException ignored) {
            // Best-effort generated directory scan.
        }
        return List.copyOf(result);
    }

    public static List<Path> collectSiblingNonJavaDirs(Path baseDir, String scope) {
        var dirs = new ArrayList<Path>();
        for (var lang : NON_JAVA_LANGUAGES) {
            var dir = baseDir.resolve("src").resolve(scope).resolve(lang);
            if (Files.isDirectory(dir)) {
                dirs.add(dir.toAbsolutePath().normalize());
            }
        }
        return List.copyOf(dirs);
    }

    public static Map<String, List<Path>> collectModuleArtifacts(Path buildDir, @Nullable String finalName) {
        var artifacts = new TreeMap<String, List<Path>>();
        var mainFiles = new ArrayList<Path>();
        var testFiles = new ArrayList<Path>();
        if (finalName != null && !finalName.isBlank()) {
            var jar = buildDir.resolve(finalName + ".jar");
            if (Files.isRegularFile(jar)) {
                mainFiles.add(jar);
            }
            var testJar = buildDir.resolve(finalName + "-tests.jar");
            if (Files.isRegularFile(testJar)) {
                testFiles.add(testJar);
            }
        }
        var classes = buildDir.resolve("classes");
        if (Files.isDirectory(classes)) {
            mainFiles.add(classes);
        }
        var testClasses = buildDir.resolve("test-classes");
        if (Files.isDirectory(testClasses)) {
            testFiles.add(testClasses);
        }
        if (!mainFiles.isEmpty()) {
            artifacts.put("main", List.copyOf(mainFiles));
        }
        if (!testFiles.isEmpty()) {
            artifacts.put("test", List.copyOf(testFiles));
        }
        return artifacts;
    }

    public static void recordSiblingReactorDep(
            String currentProjectPath,
            String siblingProjectPath,
            String siblingGav,
            boolean isTestJar,
            Set<String> outProjectDeps,
            Set<String> reactorDeps,
            Map<String, ProjectVariant> variantKeys,
            Set<String> externalArtifacts) {
        if (siblingProjectPath.equals(currentProjectPath)) {
            return;
        }
        outProjectDeps.add(siblingProjectPath);
        var variant = isTestJar ? "test" : "main";
        reactorDeps.add(siblingProjectPath + "/" + variant);
        variantKeys.put(siblingProjectPath + "|" + variant, new ProjectVariant(siblingProjectPath, variant));
        externalArtifacts.add(siblingGav);
    }

    public static void scanClasspathAnnotationProcessors(
            Collection<Path> classpath, Map<Path, Boolean> apCache, Set<Path> outAp) {
        for (var jar : classpath) {
            if (isAnnotationProcessorJar(jar, apCache)) {
                outAp.add(jar);
            }
        }
    }

    public static UnitData buildMainUnit(
            Path buildDir,
            Collection<Path> javaDirs,
            Collection<Path> generatedDirs,
            Collection<Path> otherSourceDirs,
            Collection<Path> resourceDirs,
            ResolvedUnitDeps deps,
            CompilerConfig compiler) {
        return UnitData.builder()
                .sourceSet("main")
                .javaDirs(List.copyOf(javaDirs))
                .generatedDirs(List.copyOf(generatedDirs))
                .otherSourceDirs(List.copyOf(otherSourceDirs))
                .otherClassesDirs(otherClassesDirs(buildDir, otherSourceDirs, "classes"))
                .resourceDirs(List.copyOf(resourceDirs))
                .classpath(deps.classpath())
                .annotationProcessorPath(deps.apPath())
                .dependencies(deps.reactorDeps())
                .projectVariants(deps.projectVariants())
                .externalArtifacts(deps.externalArtifacts())
                .release(compiler.release())
                .sourceCompatibility(compiler.source())
                .targetCompatibility(compiler.target())
                .encoding(compiler.encoding())
                .compilerArgs(compiler.mainArgs())
                .build();
    }

    public static UnitData buildResourceOnlyMainUnit(Collection<Path> resourceDirs, String encoding) {
        return UnitData.builder()
                .sourceSet("main")
                .javaDirs(List.of())
                .generatedDirs(List.of())
                .otherSourceDirs(List.of())
                .otherClassesDirs(List.of())
                .resourceDirs(List.copyOf(resourceDirs))
                .classpath(List.of())
                .annotationProcessorPath(List.of())
                .dependencies(List.of())
                .projectVariants(List.of())
                .externalArtifacts(List.of())
                .encoding(encoding)
                .compilerArgs(List.of())
                .build();
    }

    public static UnitData buildTestUnit(
            String projectPath,
            Path buildDir,
            boolean hasMain,
            Collection<Path> javaDirs,
            Collection<Path> generatedDirs,
            Collection<Path> otherSourceDirs,
            Collection<Path> resourceDirs,
            ResolvedUnitDeps deps,
            CompilerConfig compiler,
            List<String> testSelections) {
        var reactorDeps = new TreeSet<>(deps.reactorDeps());
        if (hasMain) {
            reactorDeps.add(projectPath + "/main");
        }
        return UnitData.builder()
                .sourceSet("test")
                .javaDirs(List.copyOf(javaDirs))
                .generatedDirs(List.copyOf(generatedDirs))
                .otherSourceDirs(List.copyOf(otherSourceDirs))
                .otherClassesDirs(otherClassesDirs(buildDir, otherSourceDirs, "test-classes"))
                .resourceDirs(List.copyOf(resourceDirs))
                .classpath(deps.classpath())
                .annotationProcessorPath(deps.apPath())
                .dependencies(List.copyOf(reactorDeps))
                .projectVariants(deps.projectVariants())
                .externalArtifacts(deps.externalArtifacts())
                .testSelections(testSelections)
                .release(compiler.testRelease())
                .sourceCompatibility(compiler.testSource())
                .targetCompatibility(compiler.testTarget())
                .encoding(compiler.encoding())
                .compilerArgs(compiler.testArgs())
                .build();
    }

    private static List<Path> otherClassesDirs(Path buildDir, Collection<Path> otherSourceDirs, String subdir) {
        var dir = buildDir.resolve(subdir);
        return !otherSourceDirs.isEmpty() && Files.isDirectory(dir) ? List.of(dir) : List.of();
    }

    static boolean isAnnotationProcessorJar(Path jar, Map<Path, Boolean> cache) {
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

    public static boolean hasAnySources(
            Collection<Path> javaDirs, Collection<Path> generatedDirs, Collection<Path> otherDirs) {
        return containsAnySourceFile(javaDirs)
                || containsAnySourceFile(generatedDirs)
                || containsAnySourceFile(otherDirs);
    }

    public static boolean containsAnySourceFile(Collection<Path> dirs) {
        for (var dir : dirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (var stream = Files.walk(dir)) {
                var found = stream.anyMatch(p -> {
                    if (!Files.isRegularFile(p)) {
                        return false;
                    }
                    var name = p.getFileName().toString();
                    return name.endsWith(".java")
                            || name.endsWith(".kt")
                            || name.endsWith(".groovy")
                            || name.endsWith(".scala");
                });
                if (found) {
                    return true;
                }
            } catch (IOException ignored) {
                // Skip unreadable source directories.
            }
        }
        return false;
    }

    /**
     * Normalizes user-provided Maven exclude patterns (accepting {@code :path}, {@code path}, or
     * {@code artifactId}) to canonical {@code :projectPath} entries for the engine.
     */
    static List<String> normalizeExcludes(List<String> rawPatterns, List<ModuleData> modules) {
        var normalized = new TreeSet<String>();
        for (var trimmed : splitCsvList(rawPatterns)) {
            var matchedArtifact = false;
            for (var mod : modules) {
                if (mod.artifactId().equals(trimmed)) {
                    normalized.add(mod.projectPath());
                    matchedArtifact = true;
                }
            }
            if (!matchedArtifact) {
                normalized.add(trimmed.startsWith(":") ? trimmed : ":" + trimmed);
            }
        }
        return List.copyOf(normalized);
    }

    static List<String> splitCsvList(List<String> raw) {
        var out = new ArrayList<String>();
        for (var item : raw) {
            for (var part : item.split(",", -1)) {
                var trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return List.copyOf(out);
    }

    public static @Nullable Integer parseInteger(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        var trimmed = raw.trim();
        if (trimmed.startsWith("1.")) {
            trimmed = trimmed.substring(2);
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static List<String> extractCompilerArgs(
            @Nullable XmlElement topCfg, @Nullable XmlElement execCfg, Map<String, String> props, boolean isTest) {
        var raw = new ArrayList<String>();
        var paramsFlag = firstNonBlank(
                childText(execCfg, "parameters"),
                childText(topCfg, "parameters"),
                props.get("maven.compiler.parameters"));
        if ("true".equalsIgnoreCase(paramsFlag)) {
            raw.add("-parameters");
        }
        var previewFlag = firstNonBlank(
                childText(execCfg, "enablePreview"),
                childText(topCfg, "enablePreview"),
                props.get("maven.compiler.enablePreview"));
        if ("true".equalsIgnoreCase(previewFlag)) {
            raw.add("--enable-preview");
        }
        collectChildValues(topCfg, isTest ? "testCompilerArgs" : "compilerArgs", raw);
        if (isTest) {
            collectChildValues(topCfg, "compilerArgs", raw);
        }
        collectChildValues(execCfg, "compilerArgs", raw);
        return filterSafeCompilerArgs(raw);
    }

    private static void collectChildValues(@Nullable XmlElement cfg, String tag, List<String> out) {
        var container = cfg != null ? cfg.child(tag) : null;
        if (container == null) {
            return;
        }
        for (var child : container.children()) {
            var val = child.value();
            if (val != null && !val.isBlank()) {
                out.add(val.trim());
            }
        }
    }

    private static List<String> filterSafeCompilerArgs(List<String> rawArgs) {
        var filtered = new ArrayList<String>();
        for (var i = 0; i < rawArgs.size(); i++) {
            var a = rawArgs.get(i);
            if (isSafeCompilerArg(a)) {
                filtered.add(a);
                if (takesNextArgValue(a) && i + 1 < rawArgs.size()) {
                    filtered.add(rawArgs.get(++i));
                }
            }
        }
        return List.copyOf(filtered);
    }

    private static boolean isSafeCompilerArg(String arg) {
        return arg.equals("--enable-preview")
                || arg.equals("-parameters")
                || arg.startsWith("-A")
                || arg.startsWith("--add-exports")
                || arg.startsWith("--add-opens")
                || arg.startsWith("--add-reads")
                || arg.startsWith("--add-modules")
                || arg.startsWith("--patch-module");
    }

    private static boolean takesNextArgValue(String arg) {
        return arg.equals("--add-exports")
                || arg.equals("--add-opens")
                || arg.equals("--add-reads")
                || arg.equals("--add-modules")
                || arg.equals("--patch-module");
    }

    private static List<Coord> extractAnnotationProcessorPaths(
            @Nullable XmlElement cfg, Map<String, String> managedVersions) {
        var container = cfg != null ? cfg.child("annotationProcessorPaths") : null;
        if (container == null) {
            return List.of();
        }
        var coords = new ArrayList<Coord>();
        for (var child : container.children()) {
            var g = child.childText("groupId");
            var a = child.childText("artifactId");
            if (g == null || a == null) {
                continue;
            }
            var v = child.childText("version");
            if (v == null) {
                v = managedVersions.get(g + ":" + a);
            }
            if (v == null || v.isBlank()) {
                continue;
            }
            var type = child.childText("type");
            coords.add(new Coord(g, a, type != null ? type : "jar", child.childText("classifier"), v));
        }
        return List.copyOf(coords);
    }

    private static void addPluginConfigMainClass(PluginData plugin, Set<String> out) {
        addIfNonBlank(out, childText(plugin.configuration(), "mainClass"));
        for (var exec : plugin.executions()) {
            var cfg = exec.configuration();
            addIfNonBlank(out, childText(cfg, "mainClass"));
            var transformers = cfg != null ? cfg.child("transformers") : null;
            if (transformers != null) {
                for (var t : transformers.children("transformer")) {
                    addIfNonBlank(out, t.childText("mainClass"));
                }
            }
        }
    }

    private static void addArchiveMainClass(PluginData plugin, Set<String> out) {
        var cfg = plugin.configuration();
        var archive = cfg != null ? cfg.child("archive") : null;
        if (archive == null) {
            return;
        }
        addIfNonBlank(out, childText(archive.child("manifest"), "mainClass"));
        addIfNonBlank(out, childText(archive.child("manifestEntries"), "Main-Class"));
    }

    private static boolean isExecutableSpringBoot(Map<String, PluginData> plugins) {
        var boot = plugins.get("org.springframework.boot:spring-boot-maven-plugin");
        if (boot == null) {
            return false;
        }
        if ("true".equalsIgnoreCase(childText(boot.configuration(), "skip"))) {
            return false;
        }
        if (boot.executions().isEmpty()) {
            return true;
        }
        var sawRepackage = false;
        for (var exec : boot.executions()) {
            if (exec.goals().contains("repackage")) {
                sawRepackage = true;
                if (!"true".equalsIgnoreCase(childText(exec.configuration(), "skip"))) {
                    return true;
                }
            }
        }
        return !sawRepackage;
    }

    private static @Nullable XmlElement findExecutionConfig(@Nullable PluginData plugin, String execId, String goal) {
        if (plugin == null) {
            return null;
        }
        XmlElement goalFallback = null;
        for (var exec : plugin.executions()) {
            var cfg = exec.configuration();
            if (cfg == null || isOverlayExecution(cfg)) {
                continue;
            }
            if (execId.equals(exec.id())) {
                return cfg;
            }
            if (goalFallback == null && exec.goals().contains(goal)) {
                goalFallback = cfg;
            }
        }
        return goalFallback;
    }

    private static boolean isOverlayExecution(XmlElement cfg) {
        return cfg.child("compileSourceRoots") != null || "true".equalsIgnoreCase(childText(cfg, "multiReleaseOutput"));
    }

    private static List<String> extractCompileSourceRoots(XmlElement cfg) {
        var roots = new ArrayList<String>();
        collectChildValues(cfg, "compileSourceRoots", roots);
        return List.copyOf(roots);
    }

    private static List<Path> resolveOverlaySourceDirs(Path baseDir, List<String> rawRoots, Set<Path> excludedDirs) {
        var resolved = new TreeSet<Path>();
        for (var raw : rawRoots) {
            if (raw.isBlank()) {
                continue;
            }
            var expanded = raw.trim();
            if (expanded.startsWith("${project.basedir}/") || expanded.startsWith("${project.basedir}\\")) {
                expanded = expanded.substring("${project.basedir}/".length());
            } else if (expanded.startsWith("${basedir}/") || expanded.startsWith("${basedir}\\")) {
                expanded = expanded.substring("${basedir}/".length());
            } else if (expanded.contains("${")) {
                continue;
            }
            var dir = baseDir.resolve(expanded).toAbsolutePath().normalize();
            if (Files.isDirectory(dir) && !excludedDirs.contains(dir)) {
                resolved.add(dir);
            }
        }
        return List.copyOf(resolved);
    }

    private static String allocateOverlaySourceSet(CompileOverlay overlay, Set<String> usedSourceSets) {
        var release = overlay.release();
        var preferred = release != null ? "java" + release : sanitizeOverlayId(overlay.id());
        if (usedSourceSets.add(preferred)) {
            return preferred;
        }
        var sanitizedId = sanitizeOverlayId(overlay.id());
        if (usedSourceSets.add(sanitizedId)) {
            return sanitizedId;
        }
        var suffix = 2;
        while (true) {
            var candidate = preferred + "-" + suffix;
            if (usedSourceSets.add(candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    private static String sanitizeOverlayId(String id) {
        var cleaned = id.trim().replaceAll("[^a-zA-Z0-9_-]", "_").replaceAll("^_+|_+$", "");
        if (cleaned.isEmpty() || cleaned.equals("main") || cleaned.equals("test")) {
            return "overlay";
        }
        return cleaned;
    }

    private static @Nullable String childText(@Nullable XmlElement el, String tag) {
        return el != null ? el.childText(tag) : null;
    }

    private static @Nullable String firstNonBlank(@Nullable String... values) {
        for (var v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static @Nullable Integer firstInt(@Nullable String... values) {
        for (var v : values) {
            var parsed = parseInteger(v);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private static void addIfNonBlank(Set<String> target, @Nullable String value) {
        if (value != null && !value.isBlank() && !value.contains("${")) {
            target.add(value.trim());
        }
    }
}
