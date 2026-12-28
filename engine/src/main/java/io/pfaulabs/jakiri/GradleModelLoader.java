package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.RuntimeFiles;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.hash.Sha256Writer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Resolves a Gradle build root and loads its [BuildModel], either by invoking Gradle with
/// the bundled `jakiri-model.init.gradle` in `$TMPDIR` (CLI mode, with external model
/// caching) or by reading pre-generated model JSON files from `modelDir` (Gradle plugin mode).
@UtilityClass
final class GradleModelLoader {
    private static final String INIT_SCRIPT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";
    private static volatile @Nullable InitScript cachedInitScript;

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class InitScript {
        final byte[] bytes;
        final String shortHash;
    }

    private record GradleRunResult(int exitCode, String output) {}

    static Path findBuildRoot(Path start) {
        var abs = start.toAbsolutePath().normalize();
        if (!Files.isDirectory(abs)) {
            throw new ToolError("path is not an existing directory: " + start);
        }
        var cur = abs;
        while (cur != null) {
            if (hasSettings(cur)) {
                return cur;
            }
            cur = cur.getParent();
        }
        if (isBuildRoot(abs)) {
            return abs;
        }
        if (hasPomAtOrAbove(abs)) {
            throw new ToolError("Maven (pom.xml) builds are analyzed with the jakiri Maven plugins rather than the"
                    + " standalone CLI:\n"
                    + "  Maven 3: mvn io.pfaulabs:jakiri-maven-plugin:" + Version.CURRENT + ":check\n"
                    + "  Maven 4: mvn io.pfaulabs:jakiri-maven4-plugin:" + Version.CURRENT + ":check");
        }
        throw new ToolError("no Gradle build found at or above " + start
                + " (expected settings.gradle.kts, settings.gradle, build.gradle.kts, or build.gradle)");
    }

    static boolean isBuildRoot(Path dir) {
        return hasSettings(dir)
                || Files.isRegularFile(dir.resolve("build.gradle.kts"))
                || Files.isRegularFile(dir.resolve("build.gradle"));
    }

    private static boolean hasSettings(Path dir) {
        return Files.isRegularFile(dir.resolve("settings.gradle.kts"))
                || Files.isRegularFile(dir.resolve("settings.gradle"));
    }

    private static boolean hasPomAtOrAbove(Path abs) {
        var cur = abs;
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("pom.xml"))) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    static BuildModel loadFromGradle(Path buildRoot, Set<String> excludedProjects) {
        try {
            var canonicalRoot = RuntimeFiles.canonicalize(buildRoot);
            var rootHash = GradleModelCache.rootHash(canonicalRoot);
            var tmpBase = GradleModelCache.tempBaseDir();
            Files.createDirectories(tmpBase);

            var cacheEnabled = GradleModelCache.isEnabled();
            var cacheDir = cacheEnabled ? GradleModelCache.resolveCacheDir(canonicalRoot) : null;
            var fingerprint = cacheEnabled
                    ? GradleModelCache.computeBuildFingerprint(canonicalRoot, excludedProjects, initScriptShortHash())
                    : null;

            return GradleModelCache.withBuildLock(
                    tmpBase,
                    rootHash,
                    () -> loadLockedFromGradle(buildRoot, excludedProjects, tmpBase, rootHash, cacheDir, fingerprint));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running Gradle model task", e);
        } catch (IOException e) {
            throw new ToolError("failed to run Gradle model task: " + e.getMessage(), e);
        }
    }

    static BuildModel readModelDir(Path buildRoot, Path modelDir, Set<String> excludedProjects) {
        return GradleModelParser.readModelDir(buildRoot, modelDir, excludedProjects)
                .model();
    }

    static String initScriptShortHash() {
        return loadInitScript().shortHash;
    }

    private static BuildModel loadLockedFromGradle(
            Path buildRoot,
            Set<String> excludedProjects,
            Path tmpBase,
            String rootHash,
            @Nullable Path cacheDir,
            @Nullable String fingerprint)
            throws IOException, InterruptedException {
        if (cacheDir != null && fingerprint != null) {
            var cached = GradleModelCache.tryLoadCachedModel(buildRoot, excludedProjects, cacheDir, fingerprint);
            if (cached != null) {
                return cached;
            }
        }

        var modelDir = tmpBase.resolve("jakiri-model-" + rootHash);
        writeModel(buildRoot, modelDir, excludedProjects);
        var loaded = GradleModelParser.readModelDir(buildRoot, modelDir, excludedProjects);
        if (cacheDir != null && fingerprint != null && loaded.cacheable()) {
            GradleModelCache.saveCachedModel(modelDir, cacheDir, fingerprint);
        }
        return loaded.model();
    }

    /// Lets Gradle write the model to `modelDir`, for [#readModelDir].
    static void writeModel(Path buildRoot, Path modelDir, Set<String> excludedProjects)
            throws IOException, InterruptedException {
        var initScript = ensureInitScript(GradleModelCache.tempBaseDir());
        Files.createDirectories(modelDir);
        GradleModelCache.deleteMatchingFiles(modelDir, ".json");

        var run = runGradleModel(buildRoot, initScript, modelDir, excludedProjects, false);
        if (run.exitCode() != 0 && isConfigCacheFailure(run.output())) {
            GradleModelCache.deleteMatchingFiles(modelDir, ".json");
            run = runGradleModel(buildRoot, initScript, modelDir, excludedProjects, true);
        }
        if (run.exitCode() != 0) {
            throw new ToolError("Gradle model task failed (exit " + run.exitCode() + "):\n"
                    + run.output().trim());
        }
    }

    private static GradleRunResult runGradleModel(
            Path buildRoot, Path initScript, Path modelDir, Set<String> excludedProjects, boolean disableConfigCache)
            throws IOException, InterruptedException {
        var cmd = new ArrayList<String>();
        var wrapper = resolveGradleCommand(buildRoot);
        if (wrapper != null) {
            cmd.add(wrapper.toString());
        } else {
            cmd.add(GradleModelCache.isWindows() ? "gradle.bat" : "gradle");
        }
        cmd.add("--init-script");
        cmd.add(initScript.toString());
        cmd.add("-Pjakiri.modelDir=" + modelDir);
        cmd.add("-Pjakiri.version=" + Version.CURRENT);
        var excludedCsv = excludedProjects.stream()
                .filter(ex -> !ex.isBlank())
                .map(String::trim)
                .sorted()
                .distinct()
                .collect(Collectors.joining(","));
        if (excludedCsv.isEmpty()) {
            cmd.add("-Pjakiri.skipArtifacts=true");
        } else {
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

        var pb = new ProcessBuilder(cmd);
        pb.directory(buildRoot.toFile());
        pb.redirectErrorStream(true);
        // Never leak jakiri's own env vars into child Gradle processes (case-insensitive for Windows).
        pb.environment().keySet().removeIf(k -> k.toUpperCase(Locale.ROOT).startsWith("JAKIRI_"));
        pb.environment().keySet().removeAll(Since.GIT_VARIABLES);

        var proc = pb.start();
        try {
            var output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            var code = proc.waitFor();
            return new GradleRunResult(code, output);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            throw e;
        }
    }

    private static boolean isConfigCacheFailure(String output) {
        if (output.isEmpty()) {
            return false;
        }
        var lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("configuration cache")
                || lower.contains("isolated projects")
                || lower.contains("configurationcache");
    }

    private static InitScript loadInitScript() {
        var existing = cachedInitScript;
        if (existing != null) {
            return existing;
        }
        try (var in = GradleModelLoader.class.getResourceAsStream(INIT_SCRIPT_RESOURCE)) {
            if (in == null) {
                throw new ToolError("internal error: missing " + INIT_SCRIPT_RESOURCE);
            }
            var bytes = in.readAllBytes();
            var shortHash = HexFormat.of().formatHex(Sha256Writer.newSha256().digest(bytes), 0, 6);
            var loaded = new InitScript(bytes, shortHash);
            cachedInitScript = loaded;
            return loaded;
        } catch (IOException e) {
            throw new ToolError("internal error: cannot read " + INIT_SCRIPT_RESOURCE + ": " + e.getMessage(), e);
        }
    }

    private static Path ensureInitScript(Path tmpBase) throws IOException {
        var init = loadInitScript();
        var target = tmpBase.resolve(
                "jakiri-init-" + Version.CURRENT.replaceAll("[^a-zA-Z0-9._-]", "_") + "-" + init.shortHash + ".gradle");
        if (Files.isRegularFile(target)) {
            try {
                if (Arrays.equals(Files.readAllBytes(target), init.bytes)) {
                    return target;
                }
            } catch (IOException ignored) {
                // Fall through to rewrite the init script if reading the existing file fails.
            }
        }
        RuntimeFiles.writeAtomic(target, init.bytes);
        return target;
    }

    private static @Nullable Path resolveGradleCommand(Path buildRoot) {
        if (!Files.isRegularFile(buildRoot.resolve("gradle/wrapper/gradle-wrapper.jar"))) {
            return null;
        }
        var win = buildRoot.resolve("gradlew.bat");
        var unix = buildRoot.resolve("gradlew");
        if (GradleModelCache.isWindows() && Files.isRegularFile(win)) {
            return win;
        }
        if (!GradleModelCache.isWindows() && Files.isRegularFile(unix) && Files.isExecutable(unix)) {
            return unix;
        }
        return null;
    }
}
