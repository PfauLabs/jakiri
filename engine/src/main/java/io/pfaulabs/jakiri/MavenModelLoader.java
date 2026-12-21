package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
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

        var sharedArgs = List.of(
                HELP_EFFECTIVE_POM_GOAL,
                DEPENDENCY_TREE_GOAL,
                "-Doutput=" + effPomFile,
                "-DoutputType=tgf",
                "-DoutputFile=" + treeFile,
                "-DappendOutput=true");
        var primaryArgs = new ArrayList<String>(sharedArgs.size() + 2);
        primaryArgs.add("generate-test-sources");
        primaryArgs.add("-Dmaven.main.skip=true");
        primaryArgs.addAll(sharedArgs);
        var run = runMaven(canonicalRoot, mavenCmd, primaryArgs);
        if (run.exitCode() != 0) {
            Files.deleteIfExists(effPomFile);
            Files.deleteIfExists(treeFile);
            var fallbackArgs = new ArrayList<String>(sharedArgs.size() + 1);
            fallbackArgs.add("generate-sources");
            fallbackArgs.addAll(sharedArgs);
            run = runMaven(canonicalRoot, mavenCmd, fallbackArgs);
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

        var hydrated = false;
        if (!parsed.missingExternalDeps().isEmpty()) {
            var offlineRun =
                    runMaven(canonicalRoot, mavenCmd, List.of(DEPENDENCY_GO_OFFLINE_GOAL, "-DexcludeReactor=true"));
            if (offlineRun.exitCode() != 0) {
                // Fallback: fetch only the missing external jars directly (works even if a project
                // plugin isn't resolvable by go-offline).
                fetchMissingArtifacts(canonicalRoot, mavenCmd, parsed.missingExternalDeps());
            }
            hydrated = true;
        }
        var remainingApDeps = parsed.missingApDeps().stream()
                .filter(c -> !Files.isRegularFile(c.resolveIn(localRepo)))
                .toList();
        if (!remainingApDeps.isEmpty()) {
            fetchMissingArtifacts(canonicalRoot, mavenCmd, remainingApDeps);
            hydrated = true;
        }
        if (hydrated) {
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

    private static BuildModelLoader.ProcessResult runMaven(Path buildRoot, String mavenCmd, List<String> args)
            throws IOException, InterruptedException {
        var cmd = new ArrayList<String>();
        cmd.add(mavenCmd);
        cmd.add("-B");
        cmd.add("-q");
        cmd.addAll(args);
        return BuildModelLoader.runBuildProcess(buildRoot, cmd);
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
                        return buildRoot.resolve(val).toAbsolutePath().normalize();
                    }
                } else if ((tok.equals("-s") || tok.equals("--settings")) && i + 1 < tokens.length) {
                    var settingsPath =
                            buildRoot.resolve(tokens[++i]).toAbsolutePath().normalize();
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
            var text = MavenEffectivePomParser.childText(root, "localRepository");
            if (text != null) {
                var resolved = text.replace("${user.home}", System.getProperty("user.home", "."));
                return Path.of(resolved).toAbsolutePath().normalize();
            }
        } catch (IOException | ToolError ignored) {
            // Fall back to default ~/.m2/repository if settings.xml cannot be parsed.
        }
        return null;
    }

    private static @Nullable String computeMavenFingerprint(
            Path canonicalRoot, Set<String> excludedProjects, String mavenCmd, Path localRepo) {
        var entries = GradleModelCache.collectBuildFiles(canonicalRoot, MavenModelLoader::isMavenBuildDefinitionFile);
        if (entries == null) {
            return null;
        }
        var md = GradleModelCache.sha256();
        GradleModelCache.updateDigest(md, "format=" + MODEL_FORMAT_MARKER);
        GradleModelCache.updateDigest(md, "version=" + Version.CURRENT);
        GradleModelCache.updateDigest(md, "java=" + Runtime.version().feature());
        GradleModelCache.updateDigest(md, "mvn=" + mavenCmd);
        GradleModelCache.updateDigest(md, "localRepo=" + localRepo);
        var javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            GradleModelCache.updateDigest(md, "javaHome=" + javaHome);
        }
        var userSettings = Path.of(System.getProperty("user.home", "."), ".m2", "settings.xml");
        if (Files.isRegularFile(userSettings)) {
            try {
                var attrs = Files.readAttributes(userSettings, BasicFileAttributes.class);
                GradleModelCache.updateDigest(
                        md,
                        "settings=" + attrs.size() + ":"
                                + attrs.lastModifiedTime().toMillis());
            } catch (IOException ignored) {
                // Best-effort settings fingerprint.
            }
        }
        for (var ex : new TreeSet<>(excludedProjects)) {
            GradleModelCache.updateDigest(md, "exclude=" + ex);
        }
        for (var e : entries.entrySet()) {
            GradleModelCache.updateDigest(md, e.getKey() + "=" + e.getValue());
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
        var relPathEl = MavenEffectivePomParser.firstChild(parentRef, "relativePath");
        if (relPathEl == null) {
            return true;
        }
        var relPathText = relPathEl.getTextContent();
        var relPath = relPathText != null ? relPathText.trim() : "";
        if (relPath.isEmpty()) {
            return false;
        }
        if (relPath.equals("..") || relPath.equals("../pom.xml")) {
            return true;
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
        for (var p : MavenEffectivePomParser.childElements(
                MavenEffectivePomParser.firstChild(projectEl, "profiles"), "profile")) {
            if (containsChildEntry(MavenEffectivePomParser.firstChild(p, "modules"), "module", childSegment)
                    || containsChildEntry(
                            MavenEffectivePomParser.firstChild(p, "subprojects"), "subproject", childSegment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExplicitSubprojectList(Element projectEl) {
        return MavenEffectivePomParser.firstChild(projectEl, "modules") != null
                || MavenEffectivePomParser.firstChild(projectEl, "subprojects") != null;
    }

    private static boolean containsChildEntry(@Nullable Element container, String tag, String childSegment) {
        for (var e : MavenEffectivePomParser.childElements(container, tag)) {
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
}
