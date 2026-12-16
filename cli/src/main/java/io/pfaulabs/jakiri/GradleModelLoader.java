package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Json;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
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

/**
 * Resolves a Gradle build root and loads its {@link BuildModel}, either by invoking Gradle with
 * the bundled {@code jakiri-model.init.gradle} in {@code $TMPDIR} (CLI mode, with external model
 * caching) or by reading pre-generated model JSON files from {@code modelDir} (Gradle plugin mode).
 */
final class GradleModelLoader {
    private static final int MODEL_FORMAT_VERSION = 1;
    private static final String INIT_SCRIPT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";
    private static final Set<String> SKIPPED_FINGERPRINT_DIRS =
            Set.of(".git", ".gradle", "build", "node_modules", "target");
    private static final Map<String, Object> JVM_LOCKS = new TreeMap<>();
    private static volatile InitScript cachedInitScript;

    private record InitScript(byte[] bytes, String shortHash) {}

    private record GradleRunResult(int exitCode, String output) {}

    private record ModelLoadResult(BuildModel model, boolean cacheable) {}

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
        try {
            Path canonicalRoot = canonicalize(buildRoot);
            String rootHash = rootHash(canonicalRoot);
            Path tmpBase = tempBaseDir();
            Files.createDirectories(tmpBase);

            boolean cacheEnabled = isCacheEnabled();
            Path cacheDir = cacheEnabled ? resolveCacheDir(canonicalRoot) : null;
            String fingerprint = cacheEnabled ? computeBuildFingerprint(canonicalRoot, excludedProjects) : null;

            Path lockFile = tmpBase.resolve("jakiri-model-" + rootHash + ".lock");
            synchronized (jvmLockFor(rootHash)) {
                try (FileChannel lockChannel = FileChannel.open(
                        lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    FileLock lock = lockChannel.lock();
                    try {
                        if (cacheEnabled && fingerprint != null) {
                            BuildModel cached = tryLoadCachedModel(buildRoot, excludedProjects, cacheDir, fingerprint);
                            if (cached != null) {
                                return cached;
                            }
                        }

                        Path initScript = ensureInitScript(tmpBase);
                        Path modelDir = tmpBase.resolve("jakiri-model-" + rootHash);
                        Files.createDirectories(modelDir);
                        deleteMatchingFiles(modelDir, ".json");

                        boolean skipArtifacts = excludedProjects.isEmpty();
                        GradleRunResult run = runGradleModel(
                                buildRoot, initScript, modelDir, skipArtifacts, false);
                        if (run.exitCode() != 0) {
                            deleteMatchingFiles(modelDir, ".json");
                            run = runGradleModel(buildRoot, initScript, modelDir, skipArtifacts, true);
                            if (run.exitCode() != 0) {
                                throw new ToolError("Gradle model task failed (exit " + run.exitCode()
                                        + "):\n" + run.output().trim());
                            }
                        }

                        ModelLoadResult loaded = loadModelDirInternal(buildRoot, modelDir, excludedProjects, false);
                        if (cacheEnabled && fingerprint != null && loaded.cacheable()) {
                            saveCachedModel(modelDir, cacheDir, fingerprint);
                        }
                        return loaded.model();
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

    static BuildModel readModelDir(Path buildRoot, Path modelDir, Set<String> excludedProjects) {
        return loadModelDirInternal(buildRoot, modelDir, excludedProjects, false).model();
    }

    static Path resolveCacheDir(Path buildRoot) {
        String hash = rootHash(canonicalize(buildRoot));
        String prop = System.getProperty("jakiri.cacheDir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).resolve("models").resolve(hash);
        }
        String env = System.getenv("JAKIRI_CACHE_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).resolve("models").resolve(hash);
        }
        return tempBaseDir().resolve("jakiri-model-cache").resolve(hash);
    }

    static String computeBuildFingerprint(Path buildRoot, Set<String> excludedProjects) {
        Path root = canonicalize(buildRoot);
        if (!Files.isDirectory(root)) {
            return null;
        }
        Map<String, String> entries = new TreeMap<>();
        boolean[] failed = {false};
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(root)) {
                        Path name = dir.getFileName();
                        if (name != null && SKIPPED_FINGERPRINT_DIRS.contains(name.toString())) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    Path fileName = file.getFileName();
                    if (fileName != null && isBuildDefinitionFile(rel, fileName.toString())) {
                        entries.put(rel, attrs.size() + ":" + attrs.lastModifiedTime().toMillis());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    Path fileName = file.getFileName();
                    if (fileName != null) {
                        String rel = root.relativize(file).toString().replace('\\', '/');
                        if (isBuildDefinitionFile(rel, fileName.toString())) {
                            failed[0] = true;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            return null;
        }
        if (failed[0]) {
            return null;
        }

        MessageDigest md = sha256();
        updateDigest(md, "version=" + Version.CURRENT);
        updateDigest(md, "init=" + loadInitScript().shortHash());
        updateDigest(md, "java=" + Runtime.version().feature());
        Set<String> sortedExcludes = new TreeSet<>(excludedProjects);
        for (String ex : sortedExcludes) {
            updateDigest(md, "exclude=" + ex);
        }
        for (Map.Entry<String, String> e : entries.entrySet()) {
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
        ModelLoadResult loaded = loadModelDirInternal(buildRoot, cacheDir, excludedProjects, true);
        if (loaded == null || !loaded.cacheable()) {
            return null;
        }
        return loaded.model();
    }

    static void saveCachedModel(Path modelDir, Path cacheDir, String fingerprint) {
        if (cacheDir == null || fingerprint == null) {
            return;
        }
        Path metaFile = cacheDir.resolve(fingerprint + ".meta");
        try {
            Files.createDirectories(cacheDir);
            deleteMatchingFiles(cacheDir, ".meta");
            deleteMatchingFiles(cacheDir, ".json");
            List<Path> jsonFiles;
            try (Stream<Path> s = Files.list(modelDir)) {
                jsonFiles = s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
            }
            if (jsonFiles.isEmpty()) {
                return;
            }
            for (Path src : jsonFiles) {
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
        if (!Files.isDirectory(modelDir)) {
            if (cacheMode) {
                return null;
            }
            throw new ToolError("Gradle model directory does not exist: " + modelDir);
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(modelDir)) {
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

        record RawProject(
                String projectPath,
                Path buildDir,
                boolean isLibrary,
                List<String> mainClasses,
                List<String> manifestClasses,
                Map<String, List<Path>> artifacts,
                List<Json.Obj> rawUnits
        ) {}

        boolean cacheable = true;
        Map<String, RawProject> projects = new TreeMap<>();
        for (Path f : files) {
            try {
                Json.Obj obj = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
                int fmt = obj.intOr("formatVersion", -1);
                if (fmt != MODEL_FORMAT_VERSION) {
                    if (cacheMode) {
                        return null;
                    }
                    throw new ToolError("stale Gradle model format version " + fmt
                            + " in " + f.getFileName() + " (expected " + MODEL_FORMAT_VERSION + ")");
                }
                String ver = obj.string("jakiriVersion");
                if (ver != null && !ver.equals(Version.CURRENT)) {
                    if (cacheMode) {
                        return null;
                    }
                    throw new ToolError("stale Gradle model written by jakiri " + ver
                            + " (current is " + Version.CURRENT + ")");
                }
                if (obj.boolOr("hasSourceGenTaskDeps", true)) {
                    cacheable = false;
                    if (cacheMode) {
                        return null;
                    }
                }
                String projectPath = obj.requireString("projectPath");
                Path buildDir = Path.of(obj.requireString("buildDir"));
                boolean isLibrary = obj.boolOr("isLibrary", false);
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
                        projectPath, buildDir, isLibrary,
                        mainClasses, manifestClasses, artifacts, rawUnits
                ));
            } catch (IOException | IllegalArgumentException e) {
                if (cacheMode) {
                    return null;
                }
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
        Set<String> usedByExcluded = new TreeSet<>();
        if (!excluded.isEmpty()) {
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

            List<String> queue = new ArrayList<>(excluded);
            while (!queue.isEmpty()) {
                String cur = queue.remove(queue.size() - 1);
                for (String dep : projectDeps.getOrDefault(cur, Set.of())) {
                    if (!excluded.contains(dep) && usedByExcluded.add(dep)) {
                        queue.add(dep);
                    }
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

        for (RawProject rp : projects.values()) {
            if (excluded.contains(rp.projectPath())) {
                continue;
            }
            mainClasses.addAll(rp.mainClasses());
            manifestClasses.addAll(rp.manifestClasses());

            for (Json.Obj uo : rp.rawUnits()) {
                String ss;
                try {
                    ss = uo.requireString("sourceSet");
                } catch (IllegalArgumentException e) {
                    if (cacheMode) {
                        return null;
                    }
                    throw new ToolError("invalid unit in project " + rp.projectPath() + ": " + e.getMessage(), e);
                }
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
                    if (cacheMode && !Files.exists(p)) {
                        return null;
                    }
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
                if (cacheMode) {
                    for (Path apEntry : ap) {
                        if (apEntry.toString().endsWith(".jar") && !Files.exists(apEntry)) {
                            return null;
                        }
                    }
                }
                List<String> deps = List.copyOf(depSet);

                units.add(new UnitModel(
                        unitId,
                        rp.projectPath(),
                        ss,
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
                        uo.stringList("compilerArgs")
                ));
            }
        }

        units.sort(Comparator.comparing(UnitModel::unitId));
        return new ModelLoadResult(
                new BuildModel(
                        buildRoot,
                        units,
                        usedByExcluded,
                        List.copyOf(mainClasses),
                        List.copyOf(manifestClasses)
                ),
                cacheable
        );
    }

    private static GradleRunResult runGradleModel(
            Path buildRoot,
            Path initScript,
            Path modelDir,
            boolean skipArtifacts,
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
        // Never leak jakiri's own env vars into child Gradle processes.
        pb.environment().keySet().removeIf(k -> k.startsWith("JAKIRI_"));

        Process proc = pb.start();
        String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = proc.waitFor();
        return new GradleRunResult(code, output);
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
                "jakiri-init-" + sanitizeFilename(Version.CURRENT) + "-" + init.shortHash() + ".gradle");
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
        if (name.equals("settings.gradle")
                || name.equals("settings.gradle.kts")
                || name.equals("build.gradle")
                || name.equals("build.gradle.kts")
                || name.equals("gradle.properties")
                || name.equals("libs.versions.toml")
                || name.equals("gradle.lockfile")
                || name.equals("gradle-wrapper.properties")
                || name.endsWith(".gradle")
                || name.endsWith(".gradle.kts")
                || name.endsWith(".versions.toml")) {
            return true;
        }
        if (rel.startsWith("buildSrc/") || rel.contains("/buildSrc/")) {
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

    private static String sanitizeFilename(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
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
