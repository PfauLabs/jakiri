package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Json;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Resolves a Gradle build root and loads its {@link BuildModel}, either by invoking Gradle with
 * the bundled {@code jakiri-model.init.gradle} in {@code $TMPDIR} (CLI mode, with external model
 * caching) or by reading pre-generated model JSON files from {@code modelDir} (Gradle plugin mode).
 */
@UtilityClass
final class GradleModelLoader {
    private static final int MODEL_FORMAT_VERSION = 2;
    private static final String INIT_SCRIPT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";
    private static final Set<String> SKIPPED_FINGERPRINT_DIRS =
            Set.of(".git", ".gradle", "build", "node_modules", "target");
    private static final Map<String, Object> JVM_LOCKS = new TreeMap<>();
    private static volatile InitScript cachedInitScript;

    private record InitScript(byte[] bytes, String shortHash) {}

    private record GradleRunResult(int exitCode, String output) {}

    private record ModelLoadResult(BuildModel model, boolean cacheable) {}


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

    private record RawProject(
            String projectPath,
            Path buildDir,
            boolean isLibrary,
            List<String> mainClasses,
            List<String> manifestClasses,
            List<String> projectDependencies,
            Map<String, List<Path>> artifacts,
            List<Json.Obj> rawUnits
    ) {}

    private record ParsedProjects(Map<String, RawProject> byPath, boolean cacheable) {}

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class BuildDefinitionCollector extends SimpleFileVisitor<Path> {
        private final Path root;
        final Map<String, String> entries = new TreeMap<>();
        boolean failed;

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            if (!dir.equals(root)) {
                var name = dir.getFileName();
                if (name != null && SKIPPED_FINGERPRINT_DIRS.contains(name.toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            var rel = root.relativize(file).toString().replace('\\', '/');
            var fileName = file.getFileName();
            if (fileName != null && isBuildDefinitionFile(rel, fileName.toString())) {
                entries.put(rel, attrs.size() + ":" + attrs.lastModifiedTime().toMillis());
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
            var fileName = file.getFileName();
            if (fileName != null) {
                var rel = root.relativize(file).toString().replace('\\', '/');
                if (isBuildDefinitionFile(rel, fileName.toString())) {
                    failed = true;
                }
            }
            return FileVisitResult.CONTINUE;
        }
    }

    static BuildModel loadFromGradle(Path buildRoot, Set<String> excludedProjects) {
        try {
            var canonicalRoot = canonicalize(buildRoot);
            var rootHash = rootHash(canonicalRoot);
            var tmpBase = tempBaseDir();
            Files.createDirectories(tmpBase);

            var cacheEnabled = isCacheEnabled();
            var cacheDir = cacheEnabled ? resolveCacheDir(canonicalRoot) : null;
            var fingerprint = cacheEnabled ? computeBuildFingerprint(canonicalRoot, excludedProjects) : null;

            var lockFile = tmpBase.resolve("jakiri-model-" + rootHash + ".lock");
            synchronized (jvmLockFor(rootHash)) {
                try (var lockChannel = FileChannel.open(
                        lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    var lock = lockChannel.lock();
                    try {
                        return loadLockedFromGradle(
                                buildRoot, excludedProjects, tmpBase, rootHash, cacheEnabled, cacheDir, fingerprint);
                    } finally {
                        lock.release();
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running Gradle model task", e);
        } catch (IOException e) {
            throw new ToolError("failed to run Gradle model task: " + e.getMessage(), e);
        }
    }

    private static BuildModel loadLockedFromGradle(
            Path buildRoot,
            Set<String> excludedProjects,
            Path tmpBase,
            String rootHash,
            boolean cacheEnabled,
            Path cacheDir,
            String fingerprint
    ) throws IOException, InterruptedException {
        if (cacheEnabled && fingerprint != null) {
            var cached = tryLoadCachedModel(buildRoot, excludedProjects, cacheDir, fingerprint);
            if (cached != null) {
                return cached;
            }
        }

        var initScript = ensureInitScript(tmpBase);
        var modelDir = tmpBase.resolve("jakiri-model-" + rootHash);
        Files.createDirectories(modelDir);
        deleteMatchingFiles(modelDir, ".json");

        var skipArtifacts = excludedProjects.isEmpty();
        var run = runGradleModel(buildRoot, initScript, modelDir, skipArtifacts, excludedProjects, false);
        if (run.exitCode() != 0 && isConfigCacheFailure(run.output())) {
            deleteMatchingFiles(modelDir, ".json");
            run = runGradleModel(buildRoot, initScript, modelDir, skipArtifacts, excludedProjects, true);
        }
        if (run.exitCode() != 0) {
            throw new ToolError("Gradle model task failed (exit " + run.exitCode()
                    + "):\n" + run.output().trim());
        }

        var loaded = loadModelDirInternal(buildRoot, modelDir, excludedProjects, false);
        if (cacheEnabled && fingerprint != null && loaded.cacheable()) {
            saveCachedModel(modelDir, cacheDir, fingerprint);
        }
        return loaded.model();
    }

    static BuildModel readModelDir(Path buildRoot, Path modelDir, Set<String> excludedProjects) {
        return loadModelDirInternal(buildRoot, modelDir, excludedProjects, false).model();
    }

    static Path resolveCacheDir(Path buildRoot) {
        var hash = rootHash(canonicalize(buildRoot));
        var prop = System.getProperty("jakiri.cacheDir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).resolve("models").resolve(hash);
        }
        var env = System.getenv("JAKIRI_CACHE_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).resolve("models").resolve(hash);
        }
        return tempBaseDir().resolve("jakiri-model-cache").resolve(hash);
    }

    static String computeBuildFingerprint(Path buildRoot, Set<String> excludedProjects) {
        var root = canonicalize(buildRoot);
        if (!Files.isDirectory(root)) {
            return null;
        }
        var collector = new BuildDefinitionCollector(root);
        try {
            Files.walkFileTree(root, collector);
        } catch (IOException ignored) {
            return null;
        }
        if (collector.failed) {
            return null;
        }

        var md = sha256();
        updateDigest(md, "version=" + Version.CURRENT);
        updateDigest(md, "init=" + loadInitScript().shortHash());
        updateDigest(md, "java=" + Runtime.version().feature());
        var javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            updateDigest(md, "javaHome=" + javaHome);
        }
        for (var ex : new TreeSet<>(excludedProjects)) {
            updateDigest(md, "exclude=" + ex);
        }
        for (var e : collector.entries.entrySet()) {
            updateDigest(md, e.getKey() + "=" + e.getValue());
        }
        return HexFormat.of().formatHex(md.digest(), 0, 16);
    }

    static BuildModel tryLoadCachedModel(
            Path buildRoot,
            Set<String> excludedProjects,
            Path cacheDir,
            String fingerprint
    ) {
        if (cacheDir == null || fingerprint == null
                || !Files.isRegularFile(cacheDir.resolve(fingerprint + ".meta"))) {
            return null;
        }
        var loaded = loadModelDirInternal(buildRoot, cacheDir, excludedProjects, true);
        return loaded != null && loaded.cacheable() ? loaded.model() : null;
    }

    static void saveCachedModel(Path modelDir, Path cacheDir, String fingerprint) {
        if (cacheDir == null || fingerprint == null) {
            return;
        }
        var metaFile = cacheDir.resolve(fingerprint + ".meta");
        try {
            Files.createDirectories(cacheDir);
            deleteMatchingFiles(cacheDir, ".meta");
            deleteMatchingFiles(cacheDir, ".json");
            List<Path> jsonFiles;
            try (var s = Files.list(modelDir)) {
                jsonFiles = s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
            }
            if (jsonFiles.isEmpty()) {
                return;
            }
            for (var src : jsonFiles) {
                Files.copy(src, cacheDir.resolve(src.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            writeAtomic(metaFile, (fingerprint + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            try {
                Files.deleteIfExists(metaFile);
            } catch (IOException ignore) {
            }
        }
    }

    private static ModelLoadResult loadModelDirInternal(
            Path buildRoot,
            Path modelDir,
            Set<String> excludedProjects,
            boolean cacheMode
    ) {
        var files = listModelFiles(modelDir, cacheMode);
        if (files == null) {
            return null;
        }
        var parsed = parseRawProjects(files, cacheMode);
        if (parsed == null) {
            return null;
        }

        var projects = parsed.byPath();
        var excluded = computeExcludedProjects(projects.keySet(), excludedProjects);
        var usedByExcluded = computeUsedByExcluded(projects, excluded);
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
                var unit = buildUnitModel(rp, uo, projects, excluded, analyzedBuildDirs, cacheMode);
                if (unit == null) {
                    return null;
                }
                units.add(unit);
            }
        }

        units.sort(Comparator.comparing(UnitModel::unitId));
        return new ModelLoadResult(
                new BuildModel(buildRoot, units, usedByExcluded, List.copyOf(mainClasses), List.copyOf(manifestClasses)),
                parsed.cacheable()
        );
    }

    private static List<Path> listModelFiles(Path modelDir, boolean cacheMode) {
        if (!Files.isDirectory(modelDir)) {
            if (cacheMode) {
                return null;
            }
            throw new ToolError("Gradle model directory does not exist: " + modelDir);
        }
        List<Path> files;
        try (var s = Files.list(modelDir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            if (cacheMode) {
                return null;
            }
            throw new ToolError("cannot read model directory " + modelDir + ": " + e.getMessage(), e);
        }
        if (files.isEmpty()) {
            if (cacheMode) {
                return null;
            }
            throw new ToolError("Gradle produced no jakiri model files in " + modelDir);
        }
        return files;
    }

    private static ParsedProjects parseRawProjects(List<Path> files, boolean cacheMode) {
        var cacheable = true;
        var projects = new TreeMap<String, RawProject>();
        for (var f : files) {
            try {
                var obj = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
                if (!validateModelHeader(obj, f, cacheMode)) {
                    return null;
                }
                if (obj.boolOr("hasSourceGenTaskDeps", true)) {
                    cacheable = false;
                    if (cacheMode) {
                        return null;
                    }
                }
                var rp = parseRawProject(obj);
                projects.put(rp.projectPath(), rp);
            } catch (IOException | IllegalArgumentException e) {
                if (cacheMode) {
                    return null;
                }
                throw new ToolError("invalid model file " + f.getFileName() + ": " + e.getMessage(), e);
            }
        }
        return new ParsedProjects(projects, cacheable);
    }

    private static boolean validateModelHeader(Json.Obj obj, Path file, boolean cacheMode) {
        var fmt = obj.intOr("formatVersion", -1);
        if (fmt != MODEL_FORMAT_VERSION) {
            if (cacheMode) {
                return false;
            }
            throw new ToolError("stale Gradle model format version " + fmt
                    + " in " + file.getFileName() + " (expected " + MODEL_FORMAT_VERSION + ")");
        }
        var ver = obj.string("jakiriVersion");
        if (ver != null && !ver.equals(Version.CURRENT)) {
            if (cacheMode) {
                return false;
            }
            throw new ToolError("stale Gradle model written by jakiri " + ver
                    + " (current is " + Version.CURRENT + ")");
        }
        return true;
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
            if (u instanceof Json.Obj uo) rawUnits.add(uo);
        }
        return new RawProject(projectPath, buildDir, isLibrary, mainClasses, manifestClasses,
                obj.stringList("projectDependencies"), artifacts, rawUnits);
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
            rp.projectDependencies().stream().filter(d -> !d.equals(rp.projectPath())).forEach(deps::add);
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

        var queue = new ArrayList<>(excluded);
        while (!queue.isEmpty()) {
            var cur = queue.remove(queue.size() - 1);
            for (var dep : projectDeps.getOrDefault(cur, Set.of())) {
                if (!excluded.contains(dep) && usedByExcluded.add(dep)) {
                    queue.add(dep);
                }
            }
        }
        return usedByExcluded;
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
            Map<String, RawProject> projects,
            Set<String> excluded,
            Set<Path> analyzedBuildDirs,
            boolean cacheMode
    ) {
        String ss;
        try {
            ss = uo.requireString("sourceSet");
        } catch (IllegalArgumentException e) {
            if (cacheMode) {
                return null;
            }
            throw new ToolError("invalid unit in project " + rp.projectPath() + ": " + e.getMessage(), e);
        }

        var cp = new ArrayList<Path>();
        var seenCp = new TreeSet<Path>();
        for (var s : uo.stringList("classpath")) {
            var p = Path.of(s).toAbsolutePath().normalize();
            if (cacheMode && !Files.exists(p)) {
                return null;
            }
            if (seenCp.add(p)) {
                cp.add(p);
            }
        }
        for (var s : uo.stringList("directClasspath")) {
            var p = Path.of(s).toAbsolutePath().normalize();
            if (isUnderAny(p, analyzedBuildDirs) && p.toString().replace('\\', '/').contains("/classes/java/")) {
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
        if (cacheMode && ap.stream().anyMatch(e -> e.toString().endsWith(".jar") && !Files.exists(e))) {
            return null;
        }

        return new UnitModel(
                rp.projectPath() + "/" + ss,
                rp.projectPath(),
                ss,
                isTestSourceSet(ss),
                rp.isLibrary(),
                uo.stringList("javaDirs").stream().map(Path::of).toList(),
                uo.stringList("generatedDirs").stream().map(Path::of).toList(),
                uo.stringList("otherSourceDirs").stream().map(Path::of).toList(),
                uo.stringList("otherClassesDirs").stream().map(Path::of).toList(),
                uo.stringList("resourceDirs").stream().map(Path::of).toList(),
                cp,
                ap,
                List.copyOf(depSet),
                uo.stringList("externalArtifacts"),
                uo.intOrNull("release"),
                uo.string("sourceCompatibility"),
                uo.string("targetCompatibility"),
                uo.string("encoding"),
                uo.stringList("compilerArgs")
        );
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
            Set<String> depSet
    ) {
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

    private static GradleRunResult runGradleModel(
            Path buildRoot,
            Path initScript,
            Path modelDir,
            boolean skipArtifacts,
            Set<String> excludedProjects,
            boolean disableConfigCache
    ) throws IOException, InterruptedException {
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
        if (skipArtifacts) {
            cmd.add("-Pjakiri.skipArtifacts=true");
        }
        var excludedCsv = excludedProjects.stream()
                .filter(ex -> ex != null && !ex.isBlank())
                .map(String::trim)
                .sorted()
                .distinct()
                .reduce((a, b) -> a + "," + b)
                .orElse("");
        if (!excludedCsv.isEmpty()) {
            cmd.add("-PjakiriExcluded=" + excludedCsv);
        }
        cmd.add("--parallel");
        if (disableConfigCache) {
            cmd.add("--no-configuration-cache");
            cmd.add("-Dorg.gradle.isolated-projects=false");
        }
        cmd.add("--warning-mode=none");
        cmd.add("--console=plain");
        cmd.add("--quiet");
        cmd.add("jakiriModel");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(buildRoot.toFile());
        pb.redirectErrorStream(true);
        // Never leak jakiri's own env vars into child Gradle processes (case-insensitive for Windows).
        pb.environment().keySet().removeIf(k -> k.toUpperCase(Locale.ROOT).startsWith("JAKIRI_"));

        Process proc = pb.start();
        try {
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = proc.waitFor();
            return new GradleRunResult(code, output);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            throw e;
        }
    }

    private static boolean isConfigCacheFailure(String output) {
        if (output == null || output.isEmpty()) {
            return false;
        }
        var lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("configuration cache")
                || lower.contains("isolated projects")
                || lower.contains("configurationcache");
    }

    private static InitScript loadInitScript() {
        InitScript existing = cachedInitScript;
        if (existing != null) {
            return existing;
        }
        try (InputStream in = GradleModelLoader.class.getResourceAsStream(INIT_SCRIPT_RESOURCE)) {
            if (in == null) {
                throw new ToolError("internal error: missing " + INIT_SCRIPT_RESOURCE);
            }
            byte[] bytes = in.readAllBytes();
            String shortHash = HexFormat.of().formatHex(sha256().digest(bytes), 0, 6);
            InitScript loaded = new InitScript(bytes, shortHash);
            cachedInitScript = loaded;
            return loaded;
        } catch (IOException e) {
            throw new ToolError("internal error: cannot read " + INIT_SCRIPT_RESOURCE + ": " + e.getMessage(), e);
        }
    }

    private static Path ensureInitScript(Path tmpBase) throws IOException {
        InitScript init = loadInitScript();
        Path target = tmpBase.resolve(
                "jakiri-init-" + Version.CURRENT.replaceAll("[^a-zA-Z0-9._-]", "_") + "-" + init.shortHash() + ".gradle");
        if (Files.isRegularFile(target)) {
            try {
                if (Arrays.equals(Files.readAllBytes(target), init.bytes())) {
                    return target;
                }
            } catch (IOException ignored) {
            }
        }
        writeAtomic(target, init.bytes());
        return target;
    }

    private static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, target.getFileName().toString() + "-", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void deleteMatchingFiles(Path dir, String suffix) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> toDelete = s.filter(p -> Files.isRegularFile(p)
                    && p.getFileName().toString().endsWith(suffix)).toList();
            for (Path p : toDelete) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean isCacheEnabled() {
        String env = System.getenv("JAKIRI_NO_CACHE");
        if ("1".equals(env) || "true".equalsIgnoreCase(env)) {
            return false;
        }
        return !Boolean.getBoolean("jakiri.noCache");
    }

    private static boolean isBuildDefinitionFile(String rel, String name) {
        if (name.equals("gradle.properties")
                || name.equals("gradle.lockfile")
                || name.equals("gradle-wrapper.properties")
                || name.endsWith(".gradle")
                || name.endsWith(".gradle.kts")
                || name.endsWith(".versions.toml")) {
            return true;
        }
        if (rel.startsWith("buildSrc/") || rel.contains("/buildSrc/")
                || rel.startsWith("build-logic/") || rel.contains("/build-logic/")) {
            return name.endsWith(".java") || name.endsWith(".kt") || name.endsWith(".groovy");
        }
        return false;
    }

    private static Object jvmLockFor(String key) {
        synchronized (JVM_LOCKS) {
            return JVM_LOCKS.computeIfAbsent(key, k -> new Object());
        }
    }

    private static Path tempBaseDir() {
        if (!isWindows()) {
            var tmpDir = System.getenv("TMPDIR");
            if (tmpDir != null && !tmpDir.isBlank()) {
                return Path.of(tmpDir);
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    private static Path canonicalize(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException ignored) {
            return p.toAbsolutePath().normalize();
        }
    }

    private static String rootHash(Path canonicalRoot) {
        byte[] digest = sha256().digest(canonicalRoot.toString().getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest, 0, 8);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void updateDigest(MessageDigest md, String line) {
        md.update(line.getBytes(StandardCharsets.UTF_8));
        md.update((byte) '\n');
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
        String lowerVariant = variant.toLowerCase(Locale.ROOT);
        String best = null;
        for (Json.Obj u : rawUnits) {
            String ss = u.string("sourceSet");
            if (ss == null || ss.equals("main")) continue;
            String lowerSs = ss.toLowerCase(Locale.ROOT);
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
        return name.toLowerCase(Locale.ROOT).contains("test");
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
}
