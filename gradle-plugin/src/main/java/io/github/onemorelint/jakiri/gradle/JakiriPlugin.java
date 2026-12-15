package io.github.onemorelint.jakiri.gradle;

import io.github.onemorelint.jakiri.api.Configuration;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import org.gradle.api.GradleException;
import org.gradle.api.IsolatedAction;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.initialization.ProjectDescriptor;
import org.gradle.api.initialization.Settings;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;
import org.gradle.api.tasks.Delete;

/**
 * Gradle Settings plugin ({@code id("io.github.onemorelint.jakiri")}) applied in
 * {@code settings.gradle(.kts)}. Fully compatible with Configuration Cache, Isolated Projects,
 * and offline builds: unpacks both the bundled {@code jakiri-model.init.gradle} and the
 * embedded zero-dependency engine JARs via a {@link ValueSource}, discovers project paths from
 * {@link ProjectDescriptor}, and wires tasks via {@code gradle.lifecycle.beforeProject}.
 */
public final class JakiriPlugin implements Plugin<Settings> {
    private static final String INIT_RESOURCE = "/io/github/onemorelint/jakiri/jakiri-model.init.gradle";
    private static final String ENGINE_PREFIX = "/io/github/onemorelint/jakiri/engine/";
    private static final String PROPS_RESOURCE = "/io/github/onemorelint/jakiri/jakiri-plugin.properties";

    @Override
    public void apply(Settings settings) {
        var version = loadVersion();
        var extension = settings.getExtensions().create("jakiri", JakiriExtension.class);
        var gradle = settings.getGradle();

        var buildRoot = settings.getRootDir();
        var modelDir = new File(buildRoot, "build/jakiri/model");
        var extra = gradle.getExtensions().getExtraProperties();
        if (!extra.has("jakiri.modelDir")) {
            extra.set("jakiri.modelDir", modelDir.getAbsolutePath());
        }
        if (!extra.has("jakiri.version")) {
            extra.set("jakiri.version", version);
        }

        // Unpack the init script and embedded engine JARs through a ValueSource so the first build
        // never invalidates the Configuration Cache entry it stores and needs no network access.
        var runtimeDir = settings.getProviders().of(BundledRuntimeSource.class, spec ->
                spec.getParameters().getDir().set(
                        new File(gradle.getGradleUserHomeDir(), "jakiri/" + version).getAbsolutePath()
                )
        ).get();
        gradle.apply(spec -> spec.from(new File(runtimeDir, "jakiri-model.init.gradle")));

        gradle.settingsEvaluated(evaluated -> {
            var modelTasks = new ArrayList<String>();
            collectModelTasks(evaluated.getRootProject(), modelTasks);
            var config = extension.toApiConfiguration();
            gradle.getLifecycle().beforeProject(new AddTasks(
                    buildRoot.getAbsolutePath(),
                    modelDir.getAbsolutePath(),
                    runtimeDir,
                    modelTasks.toArray(String[]::new),
                    config
            ));
        });
    }

    private static void collectModelTasks(ProjectDescriptor descriptor, List<String> out) {
        var prefix = descriptor.getPath().equals(":") ? "" : descriptor.getPath();
        out.add(prefix + ":jakiriModel");
        descriptor.getChildren().stream()
                .sorted(Comparator.comparing(ProjectDescriptor::getPath))
                .forEach(child -> collectModelTasks(child, out));
    }

    private static String loadVersion() {
        try (var in = JakiriPlugin.class.getResourceAsStream(PROPS_RESOURCE)) {
            if (in != null) {
                var props = new Properties();
                props.load(in);
                var v = props.getProperty("version");
                if (v != null && !v.isBlank() && !v.startsWith("$")) {
                    return v.trim();
                }
            }
        } catch (IOException ignored) {
        }
        return "0.1.0";
    }

    private static final class AddTasks implements IsolatedAction<Project>, Serializable {
        private static final long serialVersionUID = 1L;
        private final String buildRoot;
        private final String modelDir;
        private final String bundledHome;
        private final String[] modelTasks;
        private final Configuration dslConfig;

        AddTasks(
                String buildRoot,
                String modelDir,
                String bundledHome,
                String[] modelTasks,
                Configuration dslConfig
        ) {
            this.buildRoot = buildRoot;
            this.modelDir = modelDir;
            this.bundledHome = bundledHome;
            this.modelTasks = modelTasks;
            this.dslConfig = dslConfig;
        }

        @Override
        public void execute(Project project) {
            if (project.getPath().equals(":")) {
                var modelDirFile = new File(modelDir);
                project.getTasks().register("jakiriCleanModel", Delete.class, t -> {
                    t.setGroup("verification");
                    t.setDescription("Deletes cached jakiri Gradle model JSON files.");
                    t.delete(modelDirFile);
                });
                project.getTasks().register("jakiriCheck", JakiriTask.Check.class, t -> {
                    t.setGroup("verification");
                    t.setDescription("Runs jakiri whole-program Java analysis across the build.");
                    configure(project, t);
                });
                project.getTasks().register("jakiriFix", JakiriTask.Fix.class, t -> {
                    t.setGroup("verification");
                    t.setDescription("Applies mechanical jakiri fixes across the build.");
                    configure(project, t);
                });
            }

            project.getTasks().configureEach(task -> {
                if (task.getName().equals("jakiriModel")) {
                    task.dependsOn(":jakiriCleanModel");
                } else if (task.getName().equals("check")) {
                    task.dependsOn(":jakiriCheck");
                }
            });
        }

        private void configure(Project project, JakiriTask task) {
            var homeProvider = project.getProviders().gradleProperty("jakiri.home")
                    .orElse(project.getProviders().systemProperty("jakiri.home"))
                    .orElse(bundledHome);
            task.getProjectRootPath().set(buildRoot);
            task.getModelDirPath().set(modelDir);
            task.getJakiriHomePath().set(homeProvider);
            if (dslConfig != null) {
                task.getDslConfiguration().set(dslConfig);
            }
            task.dependsOn(Arrays.asList(modelTasks));
            task.getOutputs().upToDateWhen(t -> false);
        }
    }

    /**
     * Unpacks the bundled {@code jakiri-model.init.gradle} and embedded engine JARs into
     * {@code ~/.gradle/jakiri/<version>/} when missing or changed.
     */
    public abstract static class BundledRuntimeSource implements ValueSource<String, BundledRuntimeSource.Parameters> {
        public interface Parameters extends ValueSourceParameters {
            Property<String> getDir();
        }

        @Override
        public String obtain() {
            var dir = new File(getParameters().getDir().get());
            var libDir = new File(dir, "lib");
            try {
                Files.createDirectories(libDir.toPath());
                writeResourceIfChanged(INIT_RESOURCE, new File(dir, "jakiri-model.init.gradle"));

                var manifestBytes = readResource(ENGINE_PREFIX + "manifest.txt");
                var manifest = new String(manifestBytes, StandardCharsets.UTF_8);
                for (var raw : manifest.split("\n")) {
                    var jarName = raw.trim();
                    if (!jarName.isEmpty()) {
                        writeResourceIfChanged(ENGINE_PREFIX + jarName, new File(libDir, jarName));
                    }
                }
                return dir.getAbsolutePath();
            } catch (IOException e) {
                throw new GradleException("cannot unpack bundled jakiri runtime to " + dir, e);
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

        private static void writeResourceIfChanged(String resourcePath, File target) throws IOException {
            var bytes = readResource(resourcePath);
            if (target.isFile() && Arrays.equals(Files.readAllBytes(target.toPath()), bytes)) {
                return;
            }
            var parent = target.getParentFile().toPath();
            Files.createDirectories(parent);
            var temp = Files.createTempFile(parent, target.getName() + "-", ".tmp");
            Files.write(temp, bytes);
            Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
