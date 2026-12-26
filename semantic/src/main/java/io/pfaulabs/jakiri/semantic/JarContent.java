package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.hash.Sha256Writer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Tells whether a jar that was built again is still the same to `javac`.
@UtilityClass
final class JarContent {
    /// What `javac` reads from the manifest, and what an annotation processor learns about its own package.
    /// Builds like to put the time into the rest.
    private static final List<String> MANIFEST_ATTRIBUTES = List.of(
            "Automatic-Module-Name",
            "Class-Path",
            "Implementation-Title",
            "Implementation-Vendor",
            "Implementation-Version",
            "Multi-Release",
            "Specification-Title",
            "Specification-Vendor",
            "Specification-Version");

    /// A hash of the files in the jar, without their times if these do not matter, or null if it cannot be read.
    static @Nullable String hash(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            var entries = zip.stream()
                    .filter(e -> !e.isDirectory())
                    .sorted(Comparator.comparing(ZipEntry::getName))
                    .toList();
            // Of a source and a class with the same name, `javac` takes the newer one.
            var hasSources = entries.stream().anyMatch(e -> e.getName().endsWith(".java"));
            var h = new Sha256Writer();
            for (var entry : entries) {
                h.writeString(entry.getName());
                if (entry.getName().equalsIgnoreCase(JarFile.MANIFEST_NAME)) {
                    try (var in = zip.getInputStream(entry)) {
                        var attributes = new Manifest(in).getMainAttributes();
                        MANIFEST_ATTRIBUTES.forEach(name -> h.writeNullableString(attributes.getValue(name)));
                    }
                } else {
                    // The checksums are in the directory of the jar, so there is no need to unpack anything.
                    h.writeLong(entry.getSize());
                    h.writeLong(entry.getCompressedSize());
                    h.writeLong(entry.getCrc());
                }
                if (hasSources) {
                    h.writeLong(entry.getTime());
                }
            }
            return h.hexDigest();
            // jakiri-ignore[silent-exception]: the cache then goes by the time of the jar
        } catch (IOException e) {
            return null;
        }
    }
}
