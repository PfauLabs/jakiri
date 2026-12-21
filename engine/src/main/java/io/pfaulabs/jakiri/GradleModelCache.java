package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Fingerprints Gradle build definitions and manages the external disk cache and cross-process
 * lock for {@link GradleModelLoader}.
 */
@UtilityClass
final class GradleModelCache {
    private static final Set<String> SKIPPED_FINGERPRINT_DIRS =
            Set.of(".git", ".gradle", "build", "node_modules", "target");
    private static final Map<String, Object> JVM_LOCKS = new TreeMap<>();

    @FunctionalInterface
    interface LockedAction<T> {
        T run() throws IOException, InterruptedException;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class BuildDefinitionCollector extends SimpleFileVisitor<Path> {
        private final Path root;
        private final BiPredicate<String, String> matcher;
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
            if (fileName != null && matcher.test(rel, fileName.toString())) {
                entries.put(rel, attrs.size() + ":" + attrs.lastModifiedTime().toMillis());
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
            var fileName = file.getFileName();
            if (fileName != null) {
                var rel = root.relativize(file).toString().replace('\\', '/');
                if (matcher.test(rel, fileName.toString())) {
                    failed = true;
                }
            }
            return FileVisitResult.CONTINUE;
        }
    }

    static boolean isEnabled() {
        var env = System.getenv("JAKIRI_NO_CACHE");
        if (env != null && (env.equals("1") || env.equalsIgnoreCase("true"))) {
            return false;
        }
        return !Boolean.getBoolean("jakiri.noCache");
    }

    static <T> T withBuildLock(Path tmpBase, String rootHash, LockedAction<T> action)
            throws IOException, InterruptedException {
        var lockFile = tmpBase.resolve("jakiri-model-" + rootHash + ".lock");
        synchronized (jvmLockFor(rootHash)) {
            try (var lockChannel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                var lock = lockChannel.lock();
                try {
                    return action.run();
                } finally {
                    lock.release();
                }
            }
        }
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

    static @Nullable Map<String, String> collectBuildFiles(Path root, BiPredicate<String, String> matcher) {
        if (!Files.isDirectory(root)) {
            return null;
        }
        var collector = new BuildDefinitionCollector(root, matcher);
        try {
            Files.walkFileTree(root, collector);
        } catch (IOException ignored) {
            return null;
        }
        return collector.failed ? null : collector.entries;
    }

    static @Nullable String computeBuildFingerprint(
            Path buildRoot, Set<String> excludedProjects, String initScriptHash) {
        var root = canonicalize(buildRoot);
        var entries = collectBuildFiles(root, GradleModelCache::isBuildDefinitionFile);
        if (entries == null) {
            return null;
        }

        var md = sha256();
        updateDigest(md, "version=" + Version.CURRENT);
        updateDigest(md, "init=" + initScriptHash);
        updateDigest(md, "java=" + Runtime.version().feature());
        var javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            updateDigest(md, "javaHome=" + javaHome);
        }
        for (var ex : new TreeSet<>(excludedProjects)) {
            updateDigest(md, "exclude=" + ex);
        }
        for (var e : entries.entrySet()) {
            updateDigest(md, e.getKey() + "=" + e.getValue());
        }
        return HexFormat.of().formatHex(md.digest(), 0, 16);
    }

    static @Nullable BuildModel tryLoadCachedModel(
            Path buildRoot, Set<String> excludedProjects, Path cacheDir, String fingerprint) {
        if (!Files.isRegularFile(cacheDir.resolve(fingerprint + ".meta"))) {
            return null;
        }
        return GradleModelParser.tryReadCachedModelDir(buildRoot, cacheDir, excludedProjects);
    }

    static void saveCachedModel(Path modelDir, Path cacheDir, String fingerprint) {
        var metaFile = cacheDir.resolve(fingerprint + ".meta");
        try {
            Files.createDirectories(cacheDir);
            deleteMatchingFiles(cacheDir, ".meta");
            deleteMatchingFiles(cacheDir, ".json");
            List<Path> jsonFiles;
            try (var s = Files.list(modelDir)) {
                jsonFiles = s.filter(p -> p.getFileName().toString().endsWith(".json"))
                        .sorted()
                        .toList();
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
                // Best-effort cleanup of stale metadata after cache write failure.
            }
        }
    }

    static void writeAtomic(Path target, byte[] bytes) throws IOException {
        var parent = target.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("target path has no parent directory: " + target);
        }
        Files.createDirectories(parent);
        var tmp = Files.createTempFile(parent, target.getFileName().toString() + "-", ".tmp");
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

    static void deleteMatchingFiles(Path dir, String suffix) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var s = Files.list(dir)) {
            var toDelete = s.filter(p ->
                            Files.isRegularFile(p) && p.getFileName().toString().endsWith(suffix))
                    .toList();
            for (var p : toDelete) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup of an individual cache file.
                }
            }
        } catch (IOException ignored) {
            // Best-effort cache directory listing; ignore if inaccessible.
        }
    }

    static Path tempBaseDir() {
        if (!isWindows()) {
            var tmpDir = System.getenv("TMPDIR");
            if (tmpDir != null && !tmpDir.isBlank()) {
                return Path.of(tmpDir);
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    static Path canonicalize(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException ignored) {
            return p.toAbsolutePath().normalize();
        }
    }

    static String rootHash(Path canonicalRoot) {
        var digest = sha256().digest(canonicalRoot.toString().getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest, 0, 8);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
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
        if (rel.startsWith("buildSrc/")
                || rel.contains("/buildSrc/")
                || rel.startsWith("build-logic/")
                || rel.contains("/build-logic/")) {
            return name.endsWith(".java") || name.endsWith(".kt") || name.endsWith(".groovy");
        }
        return false;
    }

    private static Object jvmLockFor(String key) {
        synchronized (JVM_LOCKS) {
            return JVM_LOCKS.computeIfAbsent(key, k -> new Object());
        }
    }

    static void updateDigest(MessageDigest md, String line) {
        md.update(line.getBytes(StandardCharsets.UTF_8));
        md.update((byte) '\n');
    }
}
