package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
import java.io.File;
import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import org.gradle.api.IsolatedAction;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.initialization.ProjectDescriptor;
import org.gradle.api.initialization.Settings;
import org.gradle.api.tasks.Delete;
import org.jspecify.annotations.Nullable;

/**
 * Gradle Settings plugin ({@code id("io.pfaulabs.jakiri")}) applied in
 * {@code settings.gradle(.kts)}. Fully compatible with Configuration Cache, Isolated Projects,
 * and offline builds: unpacks both the bundled {@code jakiri-model.init.gradle} and the
 * embedded zero-dependency engine JARs via {@link BundledRuntimeSource}, discovers project paths
 * from {@link ProjectDescriptor}, and wires tasks via {@code gradle.lifecycle.beforeProject}.
 */
public final class JakiriPlugin implements Plugin<Settings> {
    private static final String PROPS_RESOURCE = "/io/pfaulabs/jakiri/jakiri.properties";

    @Override
    @SuppressWarnings("UnstableApiUsage")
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
        var runtimeDir = settings.getProviders()
                .of(
                        BundledRuntimeSource.class,
                        spec -> spec.getParameters()
                                .getDir()
                                .set(new File(gradle.getGradleUserHomeDir(), "jakiri/" + version).getAbsolutePath()))
                .get();

        gradle.settingsEvaluated(evaluated -> {
            var modelTasks = new ArrayList<String>();
            collectModelTasks(evaluated.getRootProject(), modelTasks);
            var config = extension.toApiConfiguration();
            var maxHeapSize = extension.getMaxHeapSize().getOrNull();
            if (config != null && !config.exclude().isEmpty()) {
                var excluded = new TreeSet<String>();
                RuntimeManifest.addCsvEntries(
                        gradle.getStartParameter().getProjectProperties().get("jakiriExcluded"), excluded);
                if (extra.has("jakiriExcluded")) {
                    var existing = extra.get("jakiriExcluded");
                    RuntimeManifest.addCsvEntries(existing != null ? existing.toString() : null, excluded);
                }
                for (var ex : config.exclude()) {
                    RuntimeManifest.addCsvEntries(ex, excluded);
                }
                if (!excluded.isEmpty()) {
                    extra.set("jakiriExcluded", String.join(",", excluded));
                }
            }
            gradle.apply(spec -> spec.from(new File(runtimeDir, "jakiri-model.init.gradle")));
            gradle.getLifecycle()
                    .beforeProject(new AddTasks(
                            buildRoot.getAbsolutePath(),
                            modelDir.getAbsolutePath(),
                            runtimeDir,
                            modelTasks.toArray(String[]::new),
                            config,
                            maxHeapSize));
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
            // Fall back to "unknown" when bundled version metadata cannot be read.
        }
        return "unknown";
    }

    // Kept as a class (not a private record): Gradle's JavaRecordCodec uses public getConstructor()
    // when deserializing Configuration Cache / Isolated Projects state.
    @SuppressWarnings("UnstableApiUsage")
    private static final class AddTasks implements IsolatedAction<Project>, Serializable {
        @Serial
        private static final long serialVersionUID = 2L;

        private final String buildRoot;
        private final String modelDir;
        private final String bundledHome;
        private final String[] modelTasks;
        private final @Nullable Configuration dslConfig;
        private final @Nullable String maxHeapSize;

        AddTasks(
                String buildRoot,
                String modelDir,
                String bundledHome,
                String[] modelTasks,
                @Nullable Configuration dslConfig,
                @Nullable String maxHeapSize) {
            this.buildRoot = buildRoot;
            this.modelDir = modelDir;
            this.bundledHome = bundledHome;
            this.modelTasks = modelTasks;
            this.dslConfig = dslConfig;
            this.maxHeapSize = maxHeapSize;
        }

        @Override
        public void execute(Project project) {
            if (project.getPath().equals(":")) {
                registerRootTasks(project);
            }
            project.getTasks().configureEach(task -> {
                if (task.getName().equals("jakiriModel")) {
                    task.dependsOn(":jakiriCleanModel");
                } else if (task.getName().equals("check")) {
                    task.dependsOn(":jakiriCheck");
                }
            });
        }

        private void registerRootTasks(Project project) {
            var modelDirFile = new File(modelDir);
            project.getTasks().register("jakiriCleanModel", Delete.class, t -> {
                t.setGroup("verification");
                t.setDescription("Deletes cached jakiri Gradle model JSON files.");
                t.delete(modelDirFile);
            });
            project.getTasks().register("jakiriCheck", JakiriTask.Check.class, t -> {
                t.setGroup("verification");
                t.setDescription("Runs jakiri whole-program Java analysis across the build.");
                configureCommon(t);
                t.getModelDirectory().fileValue(modelDirFile);
                var rootPath = buildRoot;
                t.getSourceInputs().from(project.fileTree(new File(rootPath), tree -> {
                    tree.include(
                            "**/*.java",
                            "**/*.kt",
                            "**/*.groovy",
                            "**/*.scala",
                            "**/src/*/resources/**",
                            "jakiri.toml",
                            "**/jakiri.toml",
                            "**/jakiri-models/**/*.toml");
                    if (dslConfig != null) {
                        for (var mf : dslConfig.modelFiles()) {
                            tree.include(mf);
                        }
                    }
                    tree.exclude("**/build/**", "**/.gradle/**", "**/.git/**", "**/node_modules/**", "**/target/**");
                }));
                t.getBaselineFile().fileProvider(project.getProviders().provider(() -> {
                    var b = t.getBaseline();
                    if (b == null || b.isBlank()) {
                        return null;
                    }
                    var f = new File(b);
                    return f.isAbsolute() ? f : new File(rootPath, b);
                }));
                t.getStampFile().set(project.getLayout().getBuildDirectory().file("jakiri/check-stamp.txt"));
                t.getOutputs().upToDateWhen(task -> {
                    var check = (JakiriTask.Check) task;
                    return check.getWriteBaseline() == null
                            && (check.getOutput() == null || check.getOutput().isBlank());
                });
            });
            project.getTasks().register("jakiriFix", JakiriTask.Fix.class, t -> {
                t.setGroup("verification");
                t.setDescription("Applies mechanical jakiri fixes across the build.");
                configureCommon(t);
                t.getOutputs().upToDateWhen(task -> false);
            });
        }

        private void configureCommon(JakiriTask task) {
            task.getProjectRootPath().set(buildRoot);
            task.getModelDirPath().set(modelDir);
            task.getJakiriHomePath().set(bundledHome);
            if (dslConfig != null) {
                task.getDslConfiguration().set(dslConfig);
            }
            if (maxHeapSize != null && !maxHeapSize.isBlank()) {
                task.getMaxHeapSize().set(maxHeapSize);
            }
            task.dependsOn(Arrays.asList(modelTasks));
        }
    }
}
