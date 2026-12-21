package io.pfaulabs.jakiri.api;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.experimental.UtilityClass;

/**
 * Loads and caches {@code io.pfaulabs.jakiri.GradleEngine} from an unpacked bundled runtime
 * directory behind an API-only parent classloader so engine classes stay isolated from Gradle
 * and Maven plugin classpaths.
 */
@UtilityClass
public final class BundledEngineLoader {
    private static final String ENGINE_CLASS = "io.pfaulabs.jakiri.GradleEngine";
    private static final Map<String, CachedEngine> CACHE = new ConcurrentHashMap<>();

    private record CachedEngine(String manifestStamp, URLClassLoader classLoader, Engine engine) {}

    public static Engine resolve(Path runtimeDir) {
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
            // Load replacement BEFORE closing the previous classloader so a failed reload never
            // leaves a closed classloader cached for subsequent builds.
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
