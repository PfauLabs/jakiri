package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Content-addressed per-unit disk cache storing {@link UnitFacts}, string literal FQ names,
 * extraction notes, compile-ABI hash, and (for non-leaf units) compiled bytecode.
 *
 * <p>Cache files live strictly outside analyzed projects (under {@code JAKIRI_CACHE_DIR},
 * {@code $XDG_CACHE_HOME/jakiri/units-v1}, {@code ~/.cache/jakiri/units-v1}, or
 * {@code $TMPDIR/jakiri-units-v1}). Disabled when {@code -Djakiri.noCache=true} or
 * {@code JAKIRI_NO_CACHE=1}.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class UnitCache {
    static final int CACHE_FORMAT_VERSION = 10;
    private static final int MAX_CP_DIR_FILES = 2_000;

    private final Path cacheDir; // null when disabled

    static UnitCache defaultInstance() {
        if (isDisabledByEnvOrProperty()) {
            return new UnitCache(null);
        }
        return new UnitCache(resolveDefaultCacheDir());
    }

    static UnitCache at(Path cacheDir) {
        return new UnitCache(cacheDir);
    }

    boolean isEnabled() {
        return cacheDir != null;
    }

    private static boolean isDisabledByEnvOrProperty() {
        if (Boolean.parseBoolean(System.getProperty("jakiri.noCache"))) {
            return true;
        }
        String env = System.getenv("JAKIRI_NO_CACHE");
        return "1".equals(env) || "true".equalsIgnoreCase(env);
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
            Set<String> stringLiteralFqNames,
            List<String> notes,
            String abiHash,
            Map<String, byte[]> bytecode
    ) {}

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
                        attrs.lastModifiedTime().toMillis()
                );
            } catch (IOException e) {
                return FileMeta.MISSING;
            }
        });
    }

    /**
     * Computes a content-addressed SHA-256 cache key for a unit, or returns {@code null} if the
     * unit cannot be soundly cached (e.g. a directory on {@code annotationProcessorPath} or an
     * unreadable/oversized classpath directory).
     */
    String computeKey(
            UnitModel unit,
            List<SourceInput> sources,
            boolean needBytecode,
            boolean fullApMode,
            String semanticModelsFingerprint,
            Map<String, String> upstreamAbis,
            ConcurrentHashMap<Path, FileMeta> fileMetaCache
    ) {
        if (!isEnabled()) {
            return null;
        }
        var md = sha256();
        var h = new HashWriter(md);
        hashUnitMetadata(unit, needBytecode, fullApMode, semanticModelsFingerprint, h);
        hashSources(sources, h);
        if (!hashPathEntries(unit.classpath(), true, fileMetaCache, h)) {
            return null;
        }
        // Skip cache if any existing annotation-processor path entry is a directory
        if (!hashPathEntries(unit.annotationProcessorPath(), false, fileMetaCache, h)) {
            return null;
        }
        hashUpstreamAbis(upstreamAbis, h);
        return HexFormat.of().formatHex(md.digest());
    }

    private static void hashUnitMetadata(
            UnitModel unit,
            boolean needBytecode,
            boolean fullApMode,
            String semanticModelsFingerprint,
            HashWriter h
    ) {
        h.writeInt(CACHE_FORMAT_VERSION);
        h.writeString(Runtime.version().toString());
        h.writeString(semanticModelsFingerprint == null ? "" : semanticModelsFingerprint);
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
        h.writeInt(unit.compilerArgs().size());
        for (var arg : unit.compilerArgs()) {
            h.writeString(arg);
        }
        h.writeInt(unit.externalArtifacts().size());
        for (var art : unit.externalArtifacts()) {
            h.writeString(art);
        }
    }

    private static void hashSources(List<SourceInput> sources, HashWriter h) {
        var sortedSources = new ArrayList<>(sources);
        sortedSources.sort(Comparator.comparing(SourceInput::relPath));
        h.writeInt(sortedSources.size());
        for (var src : sortedSources) {
            h.writeString(src.relPath());
            h.writeBoolean(src.generated());
            h.writeBytes(sha256Bytes(src.content().getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static boolean hashPathEntries(
            List<Path> paths,
            boolean allowDirectories,
            ConcurrentHashMap<Path, FileMeta> fileMetaCache,
            HashWriter h
    ) {
        h.writeInt(paths.size());
        for (var p : paths) {
            var abs = p.toAbsolutePath().normalize();
            h.writeString(abs.toString());
            var meta = statCached(abs, fileMetaCache);
            if (!meta.exists()) {
                h.writeByte((byte) 0);
            } else if (meta.isDirectory()) {
                if (!allowDirectories) {
                    return false;
                }
                h.writeByte((byte) 2);
                if (!hashClasspathDir(abs, h)) {
                    return false;
                }
            } else {
                h.writeByte((byte) 1);
                h.writeLong(meta.size());
                h.writeLong(meta.lastModifiedMillis());
            }
        }
        return true;
    }

    private static void hashUpstreamAbis(Map<String, String> upstreamAbis, HashWriter h) {
        var sortedAbis = upstreamAbis instanceof TreeMap<String, String> tm
                ? tm
                : new TreeMap<>(upstreamAbis);
        h.writeInt(sortedAbis.size());
        for (var e : sortedAbis.entrySet()) {
            h.writeString(e.getKey());
            h.writeString(e.getValue());
        }
    }

    private static boolean hashClasspathDir(Path dir, HashWriter h) {
        try (Stream<Path> walk = Files.walk(dir)) {
            var files = new ArrayList<Path>();
            var it = walk.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                if (Files.isRegularFile(p)) {
                    files.add(p);
                    if (files.size() > MAX_CP_DIR_FILES) {
                        return false;
                    }
                }
            }
            files.sort(Comparator.naturalOrder());
            h.writeInt(files.size());
            for (Path f : files) {
                BasicFileAttributes attrs = Files.readAttributes(f, BasicFileAttributes.class);
                h.writeString(dir.relativize(f).toString().replace('\\', '/'));
                h.writeLong(attrs.size());
                h.writeLong(attrs.lastModifiedTime().toMillis());
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    CachedUnit get(String key) {
        if (!isEnabled() || key == null || key.length() < 4) {
            return null;
        }
        Path file = entryPath(key);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 65536))) {
            return UnitFactsCodec.readEntry(in);
        } catch (IOException | RuntimeException ignored) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignore) {
            }
            return null;
        }
    }

    void put(String key, CachedUnit entry) {
        if (!isEnabled() || key == null || key.length() < 4 || entry == null) {
            return;
        }
        Path target = entryPath(key);
        Path parent = target.getParent();
        Path tmp = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tmp = Files.createTempFile(parent, key + ".", ".tmp");
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 65536))) {
                UnitFactsCodec.writeEntry(out, entry);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private Path entryPath(String key) {
        return cacheDir.resolve(key.substring(0, 2)).resolve(key + ".jku");
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] sha256Bytes(byte[] input) {
        return sha256().digest(input);
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class HashWriter {
        private final MessageDigest md;
        private final byte[] tmp = new byte[8];

        void writeByte(byte b) {
            md.update(b);
        }

        void writeBoolean(boolean v) {
            md.update((byte) (v ? 1 : 0));
        }

        void writeInt(int v) {
            tmp[0] = (byte) (v >>> 24);
            tmp[1] = (byte) (v >>> 16);
            tmp[2] = (byte) (v >>> 8);
            tmp[3] = (byte) v;
            md.update(tmp, 0, 4);
        }

        void writeNullableInt(Integer v) {
            if (v == null) {
                writeByte((byte) 0);
            } else {
                writeByte((byte) 1);
                writeInt(v);
            }
        }

        void writeLong(long v) {
            tmp[0] = (byte) (v >>> 56);
            tmp[1] = (byte) (v >>> 48);
            tmp[2] = (byte) (v >>> 40);
            tmp[3] = (byte) (v >>> 32);
            tmp[4] = (byte) (v >>> 24);
            tmp[5] = (byte) (v >>> 16);
            tmp[6] = (byte) (v >>> 8);
            tmp[7] = (byte) v;
            md.update(tmp, 0, 8);
        }

        void writeString(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            writeInt(bytes.length);
            md.update(bytes);
        }

        void writeNullableString(String s) {
            if (s == null) {
                writeInt(-1);
                return;
            }
            writeString(s);
        }

        void writeBytes(byte[] bytes) {
            writeInt(bytes.length);
            md.update(bytes);
        }

        void writeRaw(byte[] bytes) {
            md.update(bytes);
        }
    }
}
