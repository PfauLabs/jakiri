package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.api.Engine;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.api.RuntimeFiles;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import lombok.experimental.UtilityClass;

/**
 * Unpacks the bundled jakiri engine JARs and executes {@code io.pfaulabs.jakiri.GradleEngine}
 * in-process behind an API-only parent classloader so engine classes stay completely isolated
 * from Maven's plugin realm.
 */
@UtilityClass
public final class BundledEngineRunner {
    private static final String ENGINE_PREFIX = "/io/pfaulabs/jakiri/engine/";
    private static final String PROPERTIES_RESOURCE = "/io/pfaulabs/jakiri/jakiri.properties";
    private static final String ENGINE_CLASS = "io.pfaulabs.jakiri.GradleEngine";
    private static final Map<String, CachedEngine> CACHE = new ConcurrentHashMap<>();

    private record CachedEngine(String manifestStamp, URLClassLoader classLoader, Engine engine) {}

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
        var runtimeDir = unpackRuntime(version);
        var engine = resolveEngine(runtimeDir);
        return engine.run(request);
    }

    private static Path unpackRuntime(String version) {
        var dir = resolveRuntimeDir(version);
        var readyFile = dir.resolve(".ready");
        try {
            var manifestBytes = readResource(ENGINE_PREFIX + "manifest.txt");
            var manifest = new String(manifestBytes, StandardCharsets.UTF_8);
            var jarNames = RuntimeFiles.parseManifestJarNames(manifest);
            if (isReadyStampValid(dir, readyFile, manifest, jarNames)) {
                return dir;
            }

            var libDir = dir.resolve("lib");
            Files.createDirectories(libDir);
            var expectedJars = new TreeSet<String>();
            for (var jarName : jarNames) {
                expectedJars.add(jarName);
                writeBytesIfChanged(readResource(ENGINE_PREFIX + jarName), libDir.resolve(jarName));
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
            RuntimeFiles.writeAtomic(readyFile, manifestBytes);
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException("cannot unpack bundled jakiri runtime to " + dir, e);
        }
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

    private static Engine resolveEngine(Path runtimeDir) {
        var manifestFile = runtimeDir.resolve("manifest.txt");
        String manifest;
        try {
            manifest = Files.readString(manifestFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("failed reading jakiri engine manifest " + manifestFile, e);
        }
        var dirKey = runtimeDir.toAbsolutePath().normalize().toString();
        var cached = CACHE.compute(dirKey, (k, existing) -> {
            if (existing != null && existing.manifestStamp().equals(manifest)) {
                return existing;
            }
            var loaded = loadEngine(runtimeDir, manifest);
            if (existing != null) {
                closeQuietly(existing.classLoader());
            }
            return loaded;
        });
        return cached.engine();
    }

    private static CachedEngine loadEngine(Path runtimeDir, String manifest) {
        var libDir = runtimeDir.resolve("lib");
        var urls = new ArrayList<URL>();
        try {
            for (var jarName : RuntimeFiles.parseManifestJarNames(manifest)) {
                var jarFile = libDir.resolve(jarName);
                if (!Files.isRegularFile(jarFile)) {
                    throw new IllegalStateException("missing bundled engine jar: " + jarFile);
                }
                urls.add(jarFile.toUri().toURL());
            }
            if (urls.isEmpty()) {
                throw new IllegalStateException("empty jakiri engine manifest in " + runtimeDir);
            }
            var apiOnly = new ApiOnlyClassLoader(Engine.class.getClassLoader());
            var cl = new URLClassLoader(urls.toArray(URL[]::new), apiOnly);
            try {
                var cls = cl.loadClass(ENGINE_CLASS);
                var engine = (Engine) cls.getDeclaredConstructor().newInstance();
                return new CachedEngine(manifest, cl, engine);
            } catch (Throwable t) {
                closeQuietly(cl);
                throw t;
            }
        } catch (Exception e) {
            throw new IllegalStateException("failed to load jakiri engine from " + runtimeDir, e);
        }
    }

    private static boolean isReadyStampValid(Path dir, Path readyFile, String expectedStamp, List<String> jarNames) {
        if (!Files.isRegularFile(readyFile) || !Files.isRegularFile(dir.resolve("manifest.txt"))) {
            return false;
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

    private static byte[] readResource(String path) throws IOException {
        try (var in = BundledEngineRunner.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("jakiri plugin is missing bundled resource " + path);
            }
            return in.readAllBytes();
        }
    }

    private static void writeBytesIfChanged(byte[] bytes, Path target) throws IOException {
        if (Files.isRegularFile(target) && Arrays.equals(Files.readAllBytes(target), bytes)) {
            return;
        }
        RuntimeFiles.writeAtomic(target, bytes);
    }

    private static void closeQuietly(URLClassLoader cl) {
        try {
            cl.close();
        } catch (IOException ignored) {
            // Best-effort close when evicting a replaced engine classloader.
        }
    }

    private static final class ApiOnlyClassLoader extends ClassLoader {
        private final ClassLoader pluginLoader;

        ApiOnlyClassLoader(ClassLoader pluginLoader) {
            super(ClassLoader.getPlatformClassLoader());
            this.pluginLoader = pluginLoader;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("io.pfaulabs.jakiri.api.")) {
                return pluginLoader.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }
}
