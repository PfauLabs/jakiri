package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Engine;
import io.pfaulabs.jakiri.api.Request;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/**
 * Isolated Gradle worker action that loads the bundled engine JARs listed in {@code manifest.txt}
 * behind an API-only parent classloader and invokes {@code io.pfaulabs.jakiri.GradleEngine}.
 */
public abstract class JakiriWork implements WorkAction<JakiriWork.Params> {
    private static final String ENGINE_CLASS = "io.pfaulabs.jakiri.GradleEngine";
    private static final Map<String, CachedEngine> CACHE = new ConcurrentHashMap<>();

    private record CachedEngine(String manifestStamp, URLClassLoader classLoader, Engine engine) {}

    public interface Params extends WorkParameters {
        Property<String> getRuntimeDir();

        Property<Request> getRequest();

        Property<String> getOutcomeFile();
    }

    @Override
    public void execute() {
        var runtimeDir = new File(getParameters().getRuntimeDir().get());
        var engine = resolveEngine(runtimeDir);
        var outcome = engine.run(getParameters().getRequest().get());
        var outFile = new File(getParameters().getOutcomeFile().get());
        var parent = outFile.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (var oos = new ObjectOutputStream(new FileOutputStream(outFile))) {
            oos.writeObject(outcome);
        } catch (Exception e) {
            throw new IllegalStateException("failed writing jakiri worker outcome", e);
        }
    }

    private static Engine resolveEngine(File runtimeDir) {
        var manifestFile = new File(runtimeDir, "manifest.txt");
        String manifest;
        try {
            manifest = Files.readString(manifestFile.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("failed reading jakiri engine manifest " + manifestFile, e);
        }
        var dirKey = runtimeDir.getAbsolutePath();
        var cached = CACHE.compute(dirKey, (k, existing) -> {
            if (existing != null && existing.manifestStamp().equals(manifest)) {
                return existing;
            }
            if (existing != null) {
                closeQuietly(existing.classLoader());
            }
            return loadEngine(runtimeDir, manifest);
        });
        return cached.engine();
    }

    private static CachedEngine loadEngine(File runtimeDir, String manifest) {
        var libDir = new File(runtimeDir, "lib");
        var urls = new ArrayList<URL>();
        try {
            for (var raw : manifest.split("\n")) {
                var line = raw.trim();
                if (line.isEmpty()) {
                    continue;
                }
                var eq = line.indexOf('=');
                var jarName = eq > 0 ? line.substring(0, eq) : line;
                var jarFile = new File(libDir, jarName);
                if (!jarFile.isFile()) {
                    throw new IllegalStateException("missing bundled engine jar: " + jarFile);
                }
                urls.add(jarFile.toURI().toURL());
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
