package io.pfaulabs.jakiri.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/**
 * Unpacks the bundled {@code jakiri-model.init.gradle} and embedded engine JARs into
 * {@code ~/.gradle/jakiri/<version>/} when missing or changed.
 */
public abstract class BundledRuntimeSource implements ValueSource<String, BundledRuntimeSource.Parameters> {
    private static final String INIT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";
    private static final String ENGINE_PREFIX = "/io/pfaulabs/jakiri/engine/";

    public interface Parameters extends ValueSourceParameters {
        Property<String> getDir();
    }

    @Override
    public String obtain() {
        var dir = new File(getParameters().getDir().get());
        var readyFile = new File(dir, ".ready");
        try {
            var initBytes = readResource(INIT_RESOURCE);
            var manifestBytes = readResource(ENGINE_PREFIX + "manifest.txt");
            var manifest = new String(manifestBytes, StandardCharsets.UTF_8);
            var jarNames = RuntimeManifest.parseJarNames(manifest);
            var expectedStamp = "init=" + sha256Hex(initBytes) + "\n" + manifest;
            if (isReadyStampValid(dir, readyFile, expectedStamp, jarNames)) {
                return dir.getAbsolutePath();
            }

            var libDir = new File(dir, "lib");
            Files.createDirectories(libDir.toPath());
            writeBytesIfChanged(initBytes, new File(dir, "jakiri-model.init.gradle"));

            var expectedJars = new TreeSet<String>();
            for (var jarName : jarNames) {
                expectedJars.add(jarName);
                writeBytesIfChanged(readResource(ENGINE_PREFIX + jarName), new File(libDir, jarName));
            }
            var existingFiles = libDir.listFiles();
            if (existingFiles != null) {
                for (var existing : existingFiles) {
                    if (existing.isFile()
                            && existing.getName().endsWith(".jar")
                            && !expectedJars.contains(existing.getName())) {
                        Files.deleteIfExists(existing.toPath());
                    }
                }
            }
            writeBytesIfChanged(manifestBytes, new File(dir, "manifest.txt"));
            writeAtomic(readyFile, expectedStamp.getBytes(StandardCharsets.UTF_8));
            return dir.getAbsolutePath();
        } catch (IOException e) {
            throw new GradleException("cannot unpack bundled jakiri runtime to " + dir, e);
        }
    }

    private static boolean isReadyStampValid(
            File dir, File readyFile, String expectedStamp, Iterable<String> jarNames) {
        if (!readyFile.isFile()
                || !new File(dir, "jakiri-model.init.gradle").isFile()
                || !new File(dir, "manifest.txt").isFile()) {
            return false;
        }
        try {
            var currentStamp = Files.readString(readyFile.toPath(), StandardCharsets.UTF_8);
            if (!expectedStamp.equals(currentStamp)) {
                return false;
            }
            var libDir = new File(dir, "lib");
            for (var jarName : jarNames) {
                if (!new File(libDir, jarName).isFile()) {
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

    private static byte[] readResource(String path) throws IOException {
        try (var in = BundledRuntimeSource.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new GradleException("jakiri plugin is missing bundled resource " + path);
            }
            return in.readAllBytes();
        }
    }

    private static void writeBytesIfChanged(byte[] bytes, File target) throws IOException {
        if (target.isFile() && Arrays.equals(Files.readAllBytes(target.toPath()), bytes)) {
            return;
        }
        writeAtomic(target, bytes);
    }

    private static void writeAtomic(File target, byte[] bytes) throws IOException {
        var parent = target.getParentFile().toPath();
        Files.createDirectories(parent);
        var temp = Files.createTempFile(parent, target.getName() + "-", ".tmp");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
