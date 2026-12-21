package io.pfaulabs.jakiri.api;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Shared atomic file write and bundled-engine manifest parsing helpers used by the engine,
 * Gradle plugin, and Maven plugins.
 */
@UtilityClass
public final class RuntimeFiles {
    public static List<String> parseManifestJarNames(String manifest) {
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
}
