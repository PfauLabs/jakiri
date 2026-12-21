package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.api.BundledEngineLoader;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.api.RuntimeFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import lombok.experimental.UtilityClass;

/**
 * Unpacks the bundled jakiri engine JARs and executes {@code io.pfaulabs.jakiri.GradleEngine}
 * in-process behind an API-only parent classloader so engine classes stay completely isolated
 * from Maven's plugin realm.
 */
@UtilityClass
public final class BundledEngineRunner {
    private static final String PROPERTIES_RESOURCE = "/io/pfaulabs/jakiri/jakiri.properties";

    public static String bundledVersion() {
        try (var in = BundledEngineRunner.class.getResourceAsStream(PROPERTIES_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("jakiri plugin is missing bundled resource " + PROPERTIES_RESOURCE);
            }
            var props = new Properties();
            props.load(in);
            var version = props.getProperty("version");
            if (version == null || version.isBlank()) {
                throw new IllegalStateException("bundled jakiri.properties is missing `version`");
            }
            return version.trim();
        } catch (IOException e) {
            throw new IllegalStateException("failed reading bundled jakiri.properties", e);
        }
    }

    static Outcome run(Request request) {
        var version = bundledVersion();
        var runtimeDir = resolveRuntimeDir(version);
        try {
            RuntimeFiles.unpackBundledRuntime(BundledEngineRunner.class, runtimeDir, Map.of());
        } catch (IOException e) {
            throw new IllegalStateException("cannot unpack bundled jakiri runtime to " + runtimeDir, e);
        }
        return BundledEngineLoader.resolve(runtimeDir).run(request);
    }

    private static Path resolveRuntimeDir(String version) {
        var safeVersion = version.replaceAll("[^a-zA-Z0-9._-]", "_");
        var explicit = System.getProperty("jakiri.home");
        if (explicit != null && !explicit.isBlank()) {
            return Path.of(explicit).toAbsolutePath().normalize();
        }
        var userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            var m2Dir = Path.of(userHome, ".m2", "jakiri", safeVersion);
            try {
                Files.createDirectories(m2Dir);
                return m2Dir;
            } catch (IOException ignored) {
                // Fall back to temp directory when ~/.m2 is read-only.
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir"), "jakiri-maven-runtime", safeVersion)
                .toAbsolutePath()
                .normalize();
    }
}
