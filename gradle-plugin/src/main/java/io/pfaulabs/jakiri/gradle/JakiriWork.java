package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Engine;
import io.pfaulabs.jakiri.api.Request;
import java.io.File;
import java.io.FileOutputStream;
import java.io.ObjectOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/**
 * Isolated Gradle worker action that loads {@code jakiri-classpath.jar} behind an API-only parent
 * classloader and invokes {@code io.pfaulabs.jakiri.GradleEngine}.
 */
public abstract class JakiriWork implements WorkAction<JakiriWork.Params> {
    private static final String ENGINE_CLASS = "io.pfaulabs.jakiri.GradleEngine";
    private static final Map<String, Engine> CACHE = new ConcurrentHashMap<>();

    public interface Params extends WorkParameters {
        Property<String> getClasspathJar();

        Property<Request> getRequest();

        Property<String> getOutcomeFile();
    }

    @Override
    public void execute() {
        var cpJar = new File(getParameters().getClasspathJar().get());
        var cacheKey = cpJar.getAbsolutePath() + "@" + cpJar.lastModified();
        var engine = CACHE.computeIfAbsent(cacheKey, k -> loadEngine(cpJar));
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

    private static Engine loadEngine(File classpathJar) {
        try {
            var apiOnly = new ApiOnlyClassLoader(Engine.class.getClassLoader());
            var cl = new URLClassLoader(new URL[]{classpathJar.toURI().toURL()}, apiOnly);
            var cls = cl.loadClass(ENGINE_CLASS);
            return (Engine) cls.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new IllegalStateException("failed to load jakiri engine from " + classpathJar, e);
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
