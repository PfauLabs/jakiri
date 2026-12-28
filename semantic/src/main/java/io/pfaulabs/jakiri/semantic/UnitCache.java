package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.JavacOptions.RunCaches;
import io.pfaulabs.jakiri.semantic.hash.Sha256Writer;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Content-addressed per-unit disk cache storing [UnitFacts], string literal FQ names,
/// extraction notes, compile-ABI hash, and (for non-leaf units) compiled bytecode.
///
/// Cache files live strictly outside analyzed projects (under `JAKIRI_CACHE_DIR`,
/// `$XDG_CACHE_HOME/jakiri/units-v1`, `~/.cache/jakiri/units-v1`, or
/// `$TMPDIR/jakiri-units-v1`). Disabled when `-Djakiri.noCache=true` or
/// `JAKIRI_NO_CACHE=1`.
final class UnitCache {
    static final int CACHE_FORMAT_VERSION = 32;
    private static final int MAX_CP_DIR_FILES = 2_000;

    private final @Nullable Path cacheDir; // null when disabled

    private UnitCache(@Nullable Path cacheDir) {
        this.cacheDir = cacheDir;
    }

    static UnitCache defaultInstance() {
        if (isDisabledByEnvOrProperty()) {
            return new UnitCache(null);
        }
        return new UnitCache(resolveDefaultCacheDir());
    }

    static UnitCache at(@Nullable Path cacheDir) {
        return new UnitCache(cacheDir);
    }

    boolean isEnabled() {
        return cacheDir != null;
    }

    private static boolean isDisabledByEnvOrProperty() {
        if (Boolean.parseBoolean(System.getProperty("jakiri.noCache"))) {
            return true;
        }
        var env = System.getenv("JAKIRI_NO_CACHE");
        return env != null && (env.equals("1") || env.equalsIgnoreCase("true"));
    }

    private static Path resolveDefaultCacheDir() {
        var prop = System.getProperty("jakiri.cacheDir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop.trim(), "units-v1");
        }
        var explicit = System.getenv("JAKIRI_CACHE_DIR");
        if (explicit != null && !explicit.isBlank()) {
            return Path.of(explicit.trim(), "units-v1");
        }
        var xdg = System.getenv("XDG_CACHE_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg.trim(), "jakiri", "units-v1");
        }
        var home = System.getProperty("user.home");
        if (home != null && !home.isBlank()) {
            return Path.of(home, ".cache", "jakiri", "units-v1");
        }
        var tmp = System.getProperty("java.io.tmpdir", "/tmp");
        return Path.of(tmp, "jakiri-units-v1");
    }

    record CachedUnit(
            UnitFacts facts,
            Map<String, Set<String>> stringLiteralsByFile,
            List<String> notes,
            String abiHash,
            Map<String, byte[]> bytecode) {}

    record SourceInput(String relPath, boolean generated, String content) {}

    record FileMeta(boolean exists, boolean isDirectory, long size, long lastModifiedMillis) {
        static final FileMeta MISSING = new FileMeta(false, false, -1L, -1L);
    }

    static FileMeta statCached(Path path, ConcurrentHashMap<Path, FileMeta> cache) {
        return cache.computeIfAbsent(path, p -> {
            try {
                BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
                return new FileMeta(
                        true,
                        attrs.isDirectory(),
                        attrs.isDirectory() ? 0L : attrs.size(),
                        attrs.lastModifiedTime().toMillis());
            } catch (IOException e) {
                return FileMeta.MISSING;
            }
        });
    }

    /// Computes a content-addressed SHA-256 cache key for a unit, or returns `null` if the
    /// unit cannot be soundly cached (e.g. a directory on `annotationProcessorPath` or an
    /// unreadable/oversized classpath directory).
    @Nullable String computeKey(
            UnitModel unit,
            List<SourceInput> sources,
            boolean needBytecode,
            boolean fullApMode,
            String semanticModelsFingerprint,
            Map<String, String> upstreamAbis,
            Path buildRoot,
            RunCaches runCaches) {
        if (!isEnabled()) {
            return null;
        }
        var h = new Sha256Writer();
        hashUnitMetadata(unit, needBytecode, fullApMode, semanticModelsFingerprint, h);
        hashSources(sources, h);
        if (!hashPathEntries(unit.classpath(), true, buildRoot, runCaches, h)) {
            return null;
        }
        // Skip cache if any existing annotation-processor path entry is a directory
        if (!hashPathEntries(unit.annotationProcessorPath(), false, buildRoot, runCaches, h)) {
            return null;
        }
        hashUpstreamAbis(upstreamAbis, h);
        return h.hexDigest();
    }

    private static void hashUnitMetadata(
            UnitModel unit,
            boolean needBytecode,
            boolean fullApMode,
            String semanticModelsFingerprint,
            Sha256Writer h) {
        h.writeInt(CACHE_FORMAT_VERSION);
        h.writeString(Runtime.version().toString());
        h.writeString(semanticModelsFingerprint);
        h.writeString(unit.unitId());
        h.writeString(unit.projectPath());
        h.writeString(unit.sourceSet());
        h.writeBoolean(unit.isTest());
        h.writeBoolean(unit.isLibrary());
        h.writeBoolean(needBytecode);
        h.writeBoolean(fullApMode);
        h.writeNullableInt(unit.release());
        h.writeNullableString(unit.sourceCompatibility());
        h.writeNullableString(unit.targetCompatibility());
        h.writeNullableString(unit.encoding());
        hashStringList(unit.dependencies(), h);
        hashStringList(unit.compilerArgs(), h);
        hashStringList(unit.externalArtifacts(), h);
        hashStringList(unit.testSelections(), h);
    }

    private static void hashStringList(List<String> items, Sha256Writer h) {
        h.writeInt(items.size());
        for (var item : items) {
            h.writeString(item);
        }
    }

    private static void hashSources(List<SourceInput> sources, Sha256Writer h) {
        var sortedSources = new ArrayList<>(sources);
        sortedSources.sort(Comparator.comparing(SourceInput::relPath));
        h.writeInt(sortedSources.size());
        for (var src : sortedSources) {
            h.writeString(src.relPath());
            h.writeBoolean(src.generated());
            h.writeString(src.content());
        }
    }

    private static boolean hashPathEntries(
            List<Path> paths, boolean allowDirectories, Path buildRoot, RunCaches runCaches, Sha256Writer h) {
        h.writeInt(paths.size());
        for (var p : paths) {
            var abs = p.toAbsolutePath().normalize();
            // Relative, since `--since` checks the project in another directory each time.
            h.writeString(UnitSourceLoader.relativePath(buildRoot, abs));
            var meta = runCaches.stat(abs);
            if (!meta.exists()) {
                h.writeByte((byte) 0);
                continue;
            }
            if (meta.isDirectory() && !allowDirectories) {
                return false;
            }
            // Gradle may build the jars and classes of the project again for each run, while libraries never change.
            var content = meta.isDirectory() || abs.startsWith(buildRoot) ? runCaches.content(abs) : null;
            if (content != null) {
                h.writeByte((byte) 3);
                h.writeString(content);
            } else if (meta.isDirectory()) {
                return false;
            } else {
                h.writeByte((byte) 1);
                h.writeLong(meta.size());
                h.writeLong(meta.lastModifiedMillis());
            }
        }
        return true;
    }

    private static void hashUpstreamAbis(Map<String, String> upstreamAbis, Sha256Writer h) {
        var sortedAbis = upstreamAbis instanceof TreeMap<String, String> tm ? tm : new TreeMap<>(upstreamAbis);
        h.writeInt(sortedAbis.size());
        for (var e : sortedAbis.entrySet()) {
            h.writeString(e.getKey());
            h.writeString(e.getValue());
        }
    }

    /// A hash of the files in the directory, or null if it cannot be read or has too many of them.
    static @Nullable String dirContent(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            var files = new ArrayList<Path>();
            var it = walk.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                if (Files.isRegularFile(p)) {
                    files.add(p);
                    if (files.size() > MAX_CP_DIR_FILES) {
                        return null;
                    }
                }
            }
            files.sort(Comparator.naturalOrder());
            // Of a source and a class with the same name, `javac` takes the newer one.
            var hasSources = files.stream().anyMatch(f -> f.toString().endsWith(".java"));
            var buffer = new byte[1 << 16];
            var h = new Sha256Writer();
            h.writeInt(files.size());
            for (Path f : files) {
                h.writeString(dir.relativize(f).toString().replace('\\', '/'));
                BasicFileAttributes attrs = Files.readAttributes(f, BasicFileAttributes.class);
                h.writeLong(attrs.size());
                if (hasSources) {
                    h.writeLong(attrs.lastModifiedTime().toMillis());
                    continue;
                }
                try (var in = Files.newInputStream(f)) {
                    for (var n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                        h.writeRaw(buffer, 0, n);
                    }
                }
            }
            return h.hexDigest();
        } catch (IOException ignored) {
            return null;
        }
    }

    @Nullable CachedUnit get(String key) {
        var dir = cacheDir;
        if (dir == null || key.length() < 4) {
            return null;
        }
        Path file = entryPath(dir, key);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 65536))) {
            return UnitFactsCodec.readEntry(in);
        } catch (IOException ignored) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignore) {
                // best-effort cleanup of corrupt cache file
            }
            return null;
        }
    }

    void put(String key, CachedUnit entry) {
        var dir = cacheDir;
        if (dir == null || key.length() < 4) {
            return;
        }
        var target = entryPath(dir, key);
        var parent = target.getParent();
        if (parent == null) {
            return;
        }
        Path tmp = null;
        try {
            Files.createDirectories(parent);
            tmp = Files.createTempFile(parent, key + ".", ".tmp");
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 65536))) {
                UnitFactsCodec.writeEntry(out, entry);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignore) {
                    // best-effort cleanup of temp file
                }
            }
        }
    }

    private static Path entryPath(Path dir, String key) {
        return dir.resolve(key.substring(0, 2)).resolve(key + ".jku");
    }
}
