package io.pfaulabs.jakiri.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Shared atomic file write, path canonicalization, and bundled-engine runtime unpacking helpers
 * used by the engine, Gradle plugin, and Maven plugins.
 */
@UtilityClass
public final class RuntimeFiles {
    private static final String ENGINE_PREFIX = "/io/pfaulabs/jakiri/engine/";

    public static Path canonicalize(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException ignored) {
            return path.toAbsolutePath().normalize();
        }
    }

    static List<String> parseManifestJarNames(String manifest) {
        var names = new ArrayList<String>();
        manifest.lines().forEach(raw -> {
            var line = raw.trim();
            if (!line.isEmpty()) {
                var eq = line.indexOf('=');
                names.add(eq > 0 ? line.substring(0, eq) : line);
            }
        });
        return List.copyOf(names);
    }

    public static byte[] readBundledResource(Class<?> anchor, String resourcePath) throws IOException {
        try (var in = anchor.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IOException("jakiri plugin is missing bundled resource " + resourcePath);
            }
            return in.readAllBytes();
        }
    }

    public static Path unpackBundledRuntime(Class<?> anchor, Path dir, Map<String, byte[]> extraFiles)
            throws IOException {
        var sortedExtras = new TreeMap<>(extraFiles);
        var manifestBytes = readBundledResource(anchor, ENGINE_PREFIX + "manifest.txt");
        var manifest = new String(manifestBytes, StandardCharsets.UTF_8);
        var jarNames = parseManifestJarNames(manifest);
        var expectedStamp = buildExpectedStamp(sortedExtras, manifest);
        var readyFile = dir.resolve(".ready");
        if (isReadyStampValid(dir, readyFile, expectedStamp, jarNames, sortedExtras.keySet())) {
            return dir;
        }

        var libDir = dir.resolve("lib");
        Files.createDirectories(libDir);
        for (var entry : sortedExtras.entrySet()) {
            writeBytesIfChanged(entry.getValue(), dir.resolve(entry.getKey()));
        }

        var expectedJars = new TreeSet<String>();
        for (var jarName : jarNames) {
            expectedJars.add(jarName);
            writeBytesIfChanged(readBundledResource(anchor, ENGINE_PREFIX + jarName), libDir.resolve(jarName));
        }
        try (var existing = Files.list(libDir)) {
            for (var file : existing.toList()) {
                var name = file.getFileName().toString();
                if (Files.isRegularFile(file) && name.endsWith(".jar") && !expectedJars.contains(name)) {
                    Files.deleteIfExists(file);
                }
            }
        }
        writeBytesIfChanged(manifestBytes, dir.resolve("manifest.txt"));
        writeAtomic(readyFile, expectedStamp.getBytes(StandardCharsets.UTF_8));
        return dir;
    }

    public static void writeAtomic(Path target, byte[] bytes) throws IOException {
        var parent = target.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("target path has no parent directory: " + target);
        }
        Files.createDirectories(parent);
        var temp = Files.createTempFile(parent, target.getFileName().toString() + "-", ".tmp");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeBytesIfChanged(byte[] bytes, Path target) throws IOException {
        if (Files.isRegularFile(target) && Arrays.equals(Files.readAllBytes(target), bytes)) {
            return;
        }
        writeAtomic(target, bytes);
    }

    private static String buildExpectedStamp(Map<String, byte[]> sortedExtras, String manifest) {
        if (sortedExtras.isEmpty()) {
            return manifest;
        }
        var sb = new StringBuilder();
        for (var entry : sortedExtras.entrySet()) {
            sb.append(entry.getKey())
                    .append('=')
                    .append(sha256Hex(entry.getValue()))
                    .append('\n');
        }
        sb.append(manifest);
        return sb.toString();
    }

    private static boolean isReadyStampValid(
            Path dir, Path readyFile, String expectedStamp, List<String> jarNames, Set<String> extraFileNames) {
        if (!Files.isRegularFile(readyFile) || !Files.isRegularFile(dir.resolve("manifest.txt"))) {
            return false;
        }
        for (var extra : extraFileNames) {
            if (!Files.isRegularFile(dir.resolve(extra))) {
                return false;
            }
        }
        try {
            var currentStamp = Files.readString(readyFile, StandardCharsets.UTF_8);
            if (!expectedStamp.equals(currentStamp)) {
                return false;
            }
            var libDir = dir.resolve("lib");
            for (var jarName : jarNames) {
                if (!Files.isRegularFile(libDir.resolve(jarName))) {
                    return false;
                }
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
