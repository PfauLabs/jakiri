package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;

/**
 * Resolves Maven 3.x and Maven 4.x (including 4.0.0-rc / modelVersion 4.1.0) build roots and loads
 * their {@link BuildModel} without modifying the analyzed project, using {@code help:effective-pom}
 * and {@code dependency:tree} cached externally under {@code $TMPDIR} / {@code JAKIRI_CACHE_DIR}.
 */
@UtilityClass
final class MavenModelLoader {
    private static final String MODEL_FORMAT_MARKER = "maven-v2";
    private static final String HELP_EFFECTIVE_POM_GOAL =
            "org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom";
    private static final String DEPENDENCY_TREE_GOAL = "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree";
    private static final String DEPENDENCY_GO_OFFLINE_GOAL =
            "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:go-offline";
    private static final String DEPENDENCY_GET_GOAL = "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:get";
    private static final Set<String> SKIPPED_FINGERPRINT_DIRS =
            Set.of(".git", ".gradle", "build", "target", "node_modules");

    private record MavenRunResult(int exitCode, String output) {}

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class MavenBuildFileCollector extends SimpleFileVisitor<Path> {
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
            if (fileName != null && isMavenBuildDefinitionFile(rel, fileName.toString())) {
                entries.put(rel, attrs.size() + ":" + attrs.lastModifiedTime().toMillis());
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
            var fileName = file.getFileName();
            if (fileName != null) {
                var rel = root.relativize(file).toString().replace('\\', '/');
                if (isMavenBuildDefinitionFile(rel, fileName.toString())) {
                    failed = true;
                }
            }
            return FileVisitResult.CONTINUE;
        }
    }

    /**
     * Finds the enclosing Maven reactor root at or above {@code abs}, supporting Maven 3
     * {@code <modules>}, Maven 4 {@code <subprojects>}, Maven 4 {@code root="true"}, {@code .mvn/},
     * and Maven 4 automatic subproject discovery via {@code <parent/>}.
     */
    static @Nullable Path findMavenRoot(Path abs) {
        var cur = abs;
        while (cur != null && !Files.isRegularFile(cur.resolve("pom.xml"))) {
            cur = cur.getParent();
        }
        if (cur == null) {
            return null;
        }
        while (true) {
            var pom = cur.resolve("pom.xml");
            if (isExplicitMavenRoot(cur, pom)) {
                return cur;
            }
            var parent = cur.getParent();
            if (parent == null || !Files.isRegularFile(parent.resolve("pom.xml"))) {
                return cur;
            }
            if (!parentAggregatesChild(parent, cur)) {
                return cur;
            }
            cur = parent;
        }
    }

    static BuildModel loadFromMaven(Path buildRoot, Set<String> excludedProjects) {
        try {
            var canonicalRoot = GradleModelCache.canonicalize(buildRoot);
            var rootHash = GradleModelCache.rootHash(canonicalRoot);
            var tmpBase = GradleModelCache.tempBaseDir();
            Files.createDirectories(tmpBase);

            var mavenCmd = resolveMavenCommand(canonicalRoot);
            var localRepo = resolveLocalRepository(canonicalRoot);

            var cacheEnabled = GradleModelCache.isEnabled();
            var cacheDir = cacheEnabled ? GradleModelCache.resolveCacheDir(canonicalRoot) : null;
            var fingerprint =
                    cacheEnabled ? computeMavenFingerprint(canonicalRoot, excludedProjects, mavenCmd, localRepo) : null;

            return GradleModelCache.withBuildLock(
                    tmpBase,
                    rootHash,
                    () -> loadLockedFromMaven(
                            buildRoot,
                            canonicalRoot,
                            excludedProjects,
                            mavenCmd,
                            localRepo,
                            tmpBase,
                            rootHash,
                            cacheDir,
                            fingerprint));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running Maven model extraction", e);
        } catch (IOException e) {
            throw new ToolError("failed to run Maven model extraction: " + e.getMessage(), e);
        }
    }

    private static BuildModel loadLockedFromMaven(
            Path buildRoot,
            Path canonicalRoot,
            Set<String> excludedProjects,
            String mavenCmd,
            Path localRepo,
            Path tmpBase,
            String rootHash,
            @Nullable Path cacheDir,
            @Nullable String fingerprint)
            throws IOException, InterruptedException {
        if (cacheDir != null && fingerprint != null) {
            var cached = tryLoadCachedMavenModel(buildRoot, excludedProjects, localRepo, cacheDir, fingerprint);
            if (cached != null) {
                return cached;
            }
        }

        var workDir = tmpBase.resolve("jakiri-maven-" + rootHash);
        Files.createDirectories(workDir);
        var effPomFile = workDir.resolve("effective-pom.xml");
        var treeFile = workDir.resolve("tree.tgf");
        Files.deleteIfExists(effPomFile);
        Files.deleteIfExists(treeFile);

        var run = runMaven(
                canonicalRoot,
                mavenCmd,
                List.of(
                        "generate-test-sources",
                        "-Dmaven.main.skip=true",
                        HELP_EFFECTIVE_POM_GOAL,
                        DEPENDENCY_TREE_GOAL,
                        "-Doutput=" + effPomFile,
                        "-DoutputType=tgf",
                        "-DoutputFile=" + treeFile,
                        "-DappendOutput=true"));
        if (run.exitCode() != 0) {
            Files.deleteIfExists(effPomFile);
            Files.deleteIfExists(treeFile);
            run = runMaven(
                    canonicalRoot,
                    mavenCmd,
                    List.of(
                            "generate-sources",
                            HELP_EFFECTIVE_POM_GOAL,
                            DEPENDENCY_TREE_GOAL,
                            "-Doutput=" + effPomFile,
                            "-DoutputType=tgf",
                            "-DoutputFile=" + treeFile,
                            "-DappendOutput=true"));
        }
        if (run.exitCode() != 0) {
            throw new ToolError("Maven model extraction failed (exit " + run.exitCode() + "):\n"
                    + run.output().trim());
        }
        if (!Files.isRegularFile(effPomFile) || !Files.isRegularFile(treeFile)) {
            throw new ToolError("Maven produced no effective-pom.xml or dependency tree in " + workDir);
        }

        var effPomXml = Files.readString(effPomFile, StandardCharsets.UTF_8);
        var treeTgf = Files.readString(treeFile, StandardCharsets.UTF_8);
        var parsed = MavenModelParser.parse(buildRoot, effPomXml, treeTgf, localRepo, excludedProjects);

        if (!parsed.missingExternalDeps().isEmpty()) {
            var offlineRun =
                    runMaven(canonicalRoot, mavenCmd, List.of(DEPENDENCY_GO_OFFLINE_GOAL, "-DexcludeReactor=true"));
            if (offlineRun.exitCode() != 0) {
                // Fallback: fetch only the missing external jars directly (works even if a project
                // plugin isn't resolvable by go-offline).
                fetchMissingArtifacts(canonicalRoot, mavenCmd, parsed.missingExternalDeps());
            }
            parsed = MavenModelParser.parse(buildRoot, effPomXml, treeTgf, localRepo, excludedProjects);
        }

        if (!parsed.missingApDeps().isEmpty()) {
            fetchMissingArtifacts(canonicalRoot, mavenCmd, parsed.missingApDeps());
            parsed = MavenModelParser.parse(buildRoot, effPomXml, treeTgf, localRepo, excludedProjects);
        }

        var stillMissing = new ArrayList<String>();
        for (var c : parsed.missingExternalDeps()) {
            stillMissing.add(c.gav());
        }
        for (var c : parsed.missingApDeps()) {
            stillMissing.add(c.gav());
        }
        if (!stillMissing.isEmpty()) {
            throw new ToolError("Maven dependencies could not be resolved in local repository " + localRepo + ": "
                    + String.join(", ", stillMissing));
        }

        if (cacheDir != null && fingerprint != null) {
            saveCachedMavenModel(effPomXml, treeTgf, cacheDir, fingerprint);
        }
        return parsed.model();
    }

    private static void fetchMissingArtifacts(Path canonicalRoot, String mavenCmd, List<MavenModelParser.Coord> missing)
            throws IOException, InterruptedException {
        for (var coord : missing) {
            var run = runMaven(
                    canonicalRoot,
                    mavenCmd,
                    List.of("-N", DEPENDENCY_GET_GOAL, "-Dartifact=" + coord.artifactSpec(), "-Dtransitive=false"));
            if (run.exitCode() != 0) {
                throw new ToolError("failed to resolve Maven artifact " + coord.gav() + " (exit " + run.exitCode()
                        + "):\n" + run.output().trim());
            }
        }
    }

    private static @Nullable BuildModel tryLoadCachedMavenModel(
            Path buildRoot, Set<String> excludedProjects, Path localRepo, Path cacheDir, String fingerprint) {
        var meta = cacheDir.resolve(fingerprint + ".maven.meta");
        var effFile = cacheDir.resolve("effective-pom.xml");
        var treeFile = cacheDir.resolve("tree.tgf");
        if (!Files.isRegularFile(meta) || !Files.isRegularFile(effFile) || !Files.isRegularFile(treeFile)) {
            return null;
        }
        try {
            var effXml = Files.readString(effFile, StandardCharsets.UTF_8);
            var treeTgf = Files.readString(treeFile, StandardCharsets.UTF_8);
            var parsed = MavenModelParser.parse(buildRoot, effXml, treeTgf, localRepo, excludedProjects);
            if (!parsed.missingExternalDeps().isEmpty()
                    || !parsed.missingApDeps().isEmpty()) {
                return null;
            }
            return parsed.model();
        } catch (IOException | ToolError ignored) {
            return null;
        }
    }

    private static void saveCachedMavenModel(String effPomXml, String treeTgf, Path cacheDir, String fingerprint) {
        var meta = cacheDir.resolve(fingerprint + ".maven.meta");
        try {
            Files.createDirectories(cacheDir);
            GradleModelCache.deleteMatchingFiles(cacheDir, ".maven.meta");
            GradleModelCache.writeAtomic(
                    cacheDir.resolve("effective-pom.xml"), effPomXml.getBytes(StandardCharsets.UTF_8));
            GradleModelCache.writeAtomic(cacheDir.resolve("tree.tgf"), treeTgf.getBytes(StandardCharsets.UTF_8));
            GradleModelCache.writeAtomic(meta, (fingerprint + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            try {
                Files.deleteIfExists(meta);
            } catch (IOException ignore) {
                // Best-effort cache cleanup.
            }
        }
    }

    private static MavenRunResult runMaven(Path buildRoot, String mavenCmd, List<String> args)
            throws IOException, InterruptedException {
        var cmd = new ArrayList<String>();
        cmd.add(mavenCmd);
        cmd.add("-B");
        cmd.add("-q");
        cmd.addAll(args);

        var pb = new ProcessBuilder(cmd);
        pb.directory(buildRoot.toFile());
        pb.redirectErrorStream(true);
        // Never leak jakiri's own env vars into child Maven processes (case-insensitive for Windows).
        pb.environment().keySet().removeIf(k -> k.toUpperCase(Locale.ROOT).startsWith("JAKIRI_"));

        var proc = pb.start();
        try {
            var output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            var code = proc.waitFor();
            return new MavenRunResult(code, output);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            throw e;
        }
    }

    static String resolveMavenCommand(Path buildRoot) {
        var win = buildRoot.resolve("mvnw.cmd");
        var unix = buildRoot.resolve("mvnw");
        if (GradleModelCache.isWindows() && Files.isRegularFile(win)) {
            return win.toString();
        }
        if (!GradleModelCache.isWindows() && Files.isRegularFile(unix) && Files.isExecutable(unix)) {
            return unix.toString();
        }
        var exeName = GradleModelCache.isWindows() ? "mvn.cmd" : "mvn";
        var pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            var sep = GradleModelCache.isWindows() ? ";" : ":";
            for (var dir : pathEnv.split(sep, -1)) {
                if (dir.isBlank()) {
                    continue;
                }
                var candidate = Path.of(dir).resolve(exeName);
                if (Files.isRegularFile(candidate) && (GradleModelCache.isWindows() || Files.isExecutable(candidate))) {
                    return candidate.toString();
                }
            }
        }
        throw new ToolError("Maven build found at " + buildRoot + ", but neither ./mvnw nor `mvn` was found on PATH");
    }

    static Path resolveLocalRepository(Path buildRoot) {
        // 1. Check .mvn/maven.config for -Dmaven.repo.local=... or -s <settings.xml>
        var configLocalRepo = readLocalRepoFromMavenConfig(buildRoot);
        if (configLocalRepo != null) {
            return configLocalRepo;
        }
        // 2. Check user ~/.m2/settings.xml
        var userHome = Path.of(System.getProperty("user.home", "."));
        var userSettings = userHome.resolve(".m2/settings.xml");
        var fromUserSettings = readLocalRepoFromSettings(userSettings);
        if (fromUserSettings != null) {
            return fromUserSettings;
        }
        // 3. Check $MAVEN_HOME/conf/settings.xml if set
        var mavenHome = System.getenv("MAVEN_HOME");
        if (mavenHome != null && !mavenHome.isBlank()) {
            var fromGlobal = readLocalRepoFromSettings(Path.of(mavenHome, "conf", "settings.xml"));
            if (fromGlobal != null) {
                return fromGlobal;
            }
        }
        return userHome.resolve(".m2/repository").toAbsolutePath().normalize();
    }

    private static @Nullable Path readLocalRepoFromMavenConfig(Path buildRoot) {
        var cfg = buildRoot.resolve(".mvn/maven.config");
        if (!Files.isRegularFile(cfg)) {
            return null;
        }
        try {
            var tokens = Files.readString(cfg, StandardCharsets.UTF_8).trim().split("\\s+", -1);
            for (var i = 0; i < tokens.length; i++) {
                var tok = tokens[i];
                if (tok.startsWith("-Dmaven.repo.local=")) {
                    var val = tok.substring("-Dmaven.repo.local=".length()).trim();
                    if (!val.isEmpty()) {
                        var p = Path.of(val);
                        return (p.isAbsolute() ? p : buildRoot.resolve(p))
                                .toAbsolutePath()
                                .normalize();
                    }
                } else if ((tok.equals("-s") || tok.equals("--settings")) && i + 1 < tokens.length) {
                    var p = Path.of(tokens[++i]);
                    var settingsPath = (p.isAbsolute() ? p : buildRoot.resolve(p))
                            .toAbsolutePath()
                            .normalize();
                    var repo = readLocalRepoFromSettings(settingsPath);
                    if (repo != null) {
                        return repo;
                    }
                }
            }
        } catch (IOException ignored) {
            // Fall back to default local repository lookup.
        }
        return null;
    }

    private static @Nullable Path readLocalRepoFromSettings(Path settingsFile) {
        if (!Files.isRegularFile(settingsFile)) {
            return null;
        }
        try {
            var xml = Files.readString(settingsFile, StandardCharsets.UTF_8);
            var root = MavenEffectivePomParser.parseXml(xml, settingsFile.toString());
            for (var n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && e.getTagName().equals("localRepository")) {
                    var text = e.getTextContent();
                    if (text != null && !text.isBlank()) {
                        var resolved = text.trim().replace("${user.home}", System.getProperty("user.home", "."));
                        return Path.of(resolved).toAbsolutePath().normalize();
                    }
                }
            }
        } catch (IOException | ToolError ignored) {
            // Fall back to default ~/.m2/repository if settings.xml cannot be parsed.
        }
        return null;
    }

    private static @Nullable String computeMavenFingerprint(
            Path canonicalRoot, Set<String> excludedProjects, String mavenCmd, Path localRepo) {
        var collector = new MavenBuildFileCollector(canonicalRoot);
        try {
            Files.walkFileTree(canonicalRoot, collector);
        } catch (IOException ignored) {
            return null;
        }
        if (collector.failed) {
            return null;
        }
        var md = GradleModelCache.sha256();
        updateDigest(md, "format=" + MODEL_FORMAT_MARKER);
        updateDigest(md, "version=" + Version.CURRENT);
        updateDigest(md, "java=" + Runtime.version().feature());
        updateDigest(md, "mvn=" + mavenCmd);
        updateDigest(md, "localRepo=" + localRepo);
        var javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            updateDigest(md, "javaHome=" + javaHome);
        }
        var userSettings = Path.of(System.getProperty("user.home", "."), ".m2", "settings.xml");
        if (Files.isRegularFile(userSettings)) {
            try {
                var attrs = Files.readAttributes(userSettings, BasicFileAttributes.class);
                updateDigest(
                        md,
                        "settings=" + attrs.size() + ":"
                                + attrs.lastModifiedTime().toMillis());
            } catch (IOException ignored) {
                // Best-effort settings fingerprint.
            }
        }
        for (var ex : new TreeSet<>(excludedProjects)) {
            updateDigest(md, "exclude=" + ex);
        }
        for (var e : collector.entries.entrySet()) {
            updateDigest(md, e.getKey() + "=" + e.getValue());
        }
        return HexFormat.of().formatHex(md.digest(), 0, 16);
    }

    private static boolean isExplicitMavenRoot(Path dir, Path pomFile) {
        if (Files.isDirectory(dir.resolve(".mvn"))) {
            return true;
        }
        var rootEl = tryParsePom(pomFile);
        return rootEl != null && "true".equalsIgnoreCase(rootEl.getAttribute("root"));
    }

    private static boolean parentAggregatesChild(Path parentDir, Path childDir) {
        var parentPom = tryParsePom(parentDir.resolve("pom.xml"));
        if (parentPom == null) {
            return false;
        }
        var childName = childDir.getFileName();
        if (childName == null) {
            return false;
        }
        var childSegment = childName.toString();
        if (listsSubproject(parentPom, childSegment)) {
            return true;
        }
        // Maven 4 automatic subproject discovery: parent packaging=pom with no explicit <modules>/<subprojects>
        // and child has <parent> pointing to ../pom.xml (or empty <parent/>).
        var packaging = MavenEffectivePomParser.childText(parentPom, "packaging");
        if (!Objects.equals(packaging, "pom") || hasExplicitSubprojectList(parentPom)) {
            return false;
        }
        var childPom = tryParsePom(childDir.resolve("pom.xml"));
        if (childPom == null) {
            return false;
        }
        var parentRef = MavenEffectivePomParser.firstChild(childPom, "parent");
        if (parentRef == null) {
            return false;
        }
        var relPath = MavenEffectivePomParser.childText(parentRef, "relativePath");
        if (relPath == null || relPath.equals("..") || relPath.equals("../pom.xml")) {
            return true;
        }
        if (relPath.isEmpty()) {
            return false;
        }
        var resolved = childDir.resolve(relPath).normalize();
        return resolved.equals(parentDir) || resolved.equals(parentDir.resolve("pom.xml"));
    }

    private static boolean listsSubproject(Element projectEl, String childSegment) {
        if (containsChildEntry(MavenEffectivePomParser.firstChild(projectEl, "modules"), "module", childSegment)
                || containsChildEntry(
                        MavenEffectivePomParser.firstChild(projectEl, "subprojects"), "subproject", childSegment)) {
            return true;
        }
        var profiles = MavenEffectivePomParser.firstChild(projectEl, "profiles");
        if (profiles != null) {
            for (var n = profiles.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element p && p.getTagName().equals("profile")) {
                    if (containsChildEntry(MavenEffectivePomParser.firstChild(p, "modules"), "module", childSegment)
                            || containsChildEntry(
                                    MavenEffectivePomParser.firstChild(p, "subprojects"), "subproject", childSegment)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasExplicitSubprojectList(Element projectEl) {
        return MavenEffectivePomParser.firstChild(projectEl, "modules") != null
                || MavenEffectivePomParser.firstChild(projectEl, "subprojects") != null;
    }

    private static boolean containsChildEntry(@Nullable Element container, String tag, String childSegment) {
        if (container == null) {
            return false;
        }
        for (var n = container.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                var val = e.getTextContent().trim().replace('\\', '/');
                while (val.startsWith("./")) {
                    val = val.substring(2);
                }
                while (val.endsWith("/")) {
                    val = val.substring(0, val.length() - 1);
                }
                if (val.equals(childSegment)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static @Nullable Element tryParsePom(Path pomFile) {
        try {
            return MavenEffectivePomParser.parseXml(
                    Files.readString(pomFile, StandardCharsets.UTF_8), pomFile.toString());
        } catch (IOException | ToolError ignored) {
            return null;
        }
    }

    private static boolean isMavenBuildDefinitionFile(String rel, String name) {
        return name.equals("pom.xml")
                || rel.equals(".mvn/maven.config")
                || rel.equals(".mvn/jvm.config")
                || rel.equals(".mvn/extensions.xml")
                || rel.equals(".mvn/wrapper/maven-wrapper.properties");
    }

    private static void updateDigest(MessageDigest md, String line) {
        md.update(line.getBytes(StandardCharsets.UTF_8));
        md.update((byte) '\n');
    }
}
