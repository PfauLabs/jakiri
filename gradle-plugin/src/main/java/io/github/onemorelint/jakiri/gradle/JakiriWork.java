package io.github.onemorelint.jakiri.gradle;

import io.github.onemorelint.jakiri.api.Engine;
import io.github.onemorelint.jakiri.api.Outcome;
import io.github.onemorelint.jakiri.api.Request;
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
 * classloader and invokes {@code io.github.onemorelint.jakiri.GradleEngine}.
 */
public abstract class JakiriWork implements WorkAction<JakiriWork.Params> {
    private static final String ENGINE_CLASS = "io.github.onemorelint.jakiri.GradleEngine";
    private static final Map<String, Engine> CACHE = new ConcurrentHashMap<>();

    public interface Params extends WorkParameters {
        Property<String> getClasspathJar();

        Property<Request> getRequest();

        Property<String> getOutcomeFile();
    }

    @Override
    public void execute() {
        File cpJar = new File(getParameters().getClasspathJar().get());
        String cacheKey = cpJar.getAbsolutePath() + "@" + cpJar.lastModified();
        Engine engine = CACHE.computeIfAbsent(cacheKey, k -> loadEngine(cpJar));
        Outcome outcome = engine.run(getParameters().getRequest().get());
        File outFile = new File(getParameters().getOutcomeFile().get());
        File parent = outFile.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(outFile))) {
            oos.writeObject(outcome);
        } catch (Exception e) {
            throw new IllegalStateException("failed writing jakiri worker outcome", e);
        }
    }

    private static Engine loadEngine(File classpathJar) {
        try {
            ClassLoader apiOnly = new ApiOnlyClassLoader(Engine.class.getClassLoader());
            URLClassLoader cl = new URLClassLoader(new URL[]{classpathJar.toURI().toURL()}, apiOnly);
            Class<?> cls = cl.loadClass(ENGINE_CLASS);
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
            if (name.startsWith("io.github.onemorelint.jakiri.api.")) {
                return pluginLoader.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }
}
