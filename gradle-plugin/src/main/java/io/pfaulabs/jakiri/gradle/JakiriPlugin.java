package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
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
 * Gradle Settings plugin ({@code id("io.pfaulabs.jakiri")}) applied in
 * {@code settings.gradle(.kts)}. Fully compatible with Configuration Cache, Isolated Projects,
 * and offline builds: unpacks both the bundled {@code jakiri-model.init.gradle} and the
 * embedded zero-dependency engine JARs via a {@link ValueSource}, discovers project paths from
 * {@link ProjectDescriptor}, and wires tasks via {@code gradle.lifecycle.beforeProject}.
 */
public final class JakiriPlugin implements Plugin<Settings> {
    private static final String INIT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";
    private static final String ENGINE_PREFIX = "/io/pfaulabs/jakiri/engine/";
    private static final String PROPS_RESOURCE = "/io/pfaulabs/jakiri/jakiri.properties";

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

        gradle.settingsEvaluated(evaluated -> {
            var modelTasks = new ArrayList<String>();
            collectModelTasks(evaluated.getRootProject(), modelTasks);
            var config = extension.toApiConfiguration();
            var maxHeapSize = extension.getMaxHeapSize().getOrNull();
            if (config != null && !config.exclude().isEmpty()) {
                var excluded = new TreeSet<String>();
                addCsvEntries(gradle.getStartParameter().getProjectProperties().get("jakiriExcluded"), excluded);
                if (extra.has("jakiriExcluded")) {
                    var existing = extra.get("jakiriExcluded");
                    addCsvEntries(existing != null ? existing.toString() : null, excluded);
                }
                for (var ex : config.exclude()) {
                    addCsvEntries(ex, excluded);
                }
                if (!excluded.isEmpty()) {
                    extra.set("jakiriExcluded", String.join(",", excluded));
                }
            }
            gradle.apply(spec -> spec.from(new File(runtimeDir, "jakiri-model.init.gradle")));
            gradle.getLifecycle().beforeProject(new AddTasks(
                    buildRoot.getAbsolutePath(),
                    modelDir.getAbsolutePath(),
                    runtimeDir,
                    modelTasks.toArray(String[]::new),
                    config,
                    maxHeapSize
            ));
        });
    }

    private static void addCsvEntries(String raw, TreeSet<String> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (var part : raw.split(",")) {
            var trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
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
        return "unknown";
    }

    // Kept as a class (not a private record): Gradle's JavaRecordCodec uses public getConstructor()
    // when deserializing Configuration Cache / Isolated Projects state.
    private static final class AddTasks implements IsolatedAction<Project>, Serializable {
        private static final long serialVersionUID = 2L;
        private final String buildRoot;
        private final String modelDir;
        private final String bundledHome;
        private final String[] modelTasks;
        private final Configuration dslConfig;
        private final String maxHeapSize;

        AddTasks(
                String buildRoot,
                String modelDir,
                String bundledHome,
                String[] modelTasks,
                Configuration dslConfig,
                String maxHeapSize
        ) {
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
                            "**/*.java", "**/*.kt", "**/*.groovy", "**/*.scala",
                            "**/src/*/resources/**", "jakiri.toml", "**/jakiri.toml", "**/jakiri-models/**/*.toml"
                    );
                    if (dslConfig != null) {
                        for (var mf : dslConfig.modelFiles()) {
                            tree.include(mf);
                        }
                    }
                    tree.exclude("**/build/**", "**/.gradle/**", "**/.git/**");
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
            var readyFile = new File(dir, ".ready");
            try {
                var initBytes = readResource(INIT_RESOURCE);
                var manifestBytes = readResource(ENGINE_PREFIX + "manifest.txt");
                var manifest = new String(manifestBytes, StandardCharsets.UTF_8);
                var expectedStamp = "init=" + sha256Hex(initBytes) + "\n" + manifest;
                if (isReadyStampValid(dir, readyFile, expectedStamp, manifest)) {
                    return dir.getAbsolutePath();
                }

                var libDir = new File(dir, "lib");
                Files.createDirectories(libDir.toPath());
                writeBytesIfChanged(initBytes, new File(dir, "jakiri-model.init.gradle"));

                var expectedJars = new TreeSet<String>();
                for (var raw : manifest.split("\n")) {
                    var jarName = parseManifestJarName(raw);
                    if (jarName != null) {
                        expectedJars.add(jarName);
                        writeBytesIfChanged(readResource(ENGINE_PREFIX + jarName), new File(libDir, jarName));
                    }
                }
                var existingFiles = libDir.listFiles();
                if (existingFiles != null) {
                    for (var existing : existingFiles) {
                        if (existing.isFile() && existing.getName().endsWith(".jar")
                                && !expectedJars.contains(existing.getName())) {
                            Files.deleteIfExists(existing.toPath());
                        }
                    }
                }
                writeBytesIfChanged(manifestBytes, new File(dir, "manifest.txt"));
                writeAtomic(readyFile, expectedStamp.getBytes(StandardCharsets.UTF_8));
                return dir.getAbsolutePath();
            } catch (IOException e) {
                throw new GradleException("cannot unpack bundled jakiri runtime to " + dir, e);
            }
        }

        private static String parseManifestJarName(String raw) {
            var line = raw.trim();
            if (line.isEmpty()) {
                return null;
            }
            var eq = line.indexOf('=');
            return eq > 0 ? line.substring(0, eq) : line;
        }

        private static boolean isReadyStampValid(File dir, File readyFile, String expectedStamp, String manifest) {
            if (!readyFile.isFile()
                    || !new File(dir, "jakiri-model.init.gradle").isFile()
                    || !new File(dir, "manifest.txt").isFile()) {
                return false;
            }
            try {
                var currentStamp = Files.readString(readyFile.toPath(), StandardCharsets.UTF_8);
                if (!expectedStamp.equals(currentStamp)) {
                    return false;
                }
                var libDir = new File(dir, "lib");
                for (var raw : manifest.split("\n")) {
                    var jarName = parseManifestJarName(raw);
                    if (jarName != null && !new File(libDir, jarName).isFile()) {
                        return false;
                    }
                }
                return true;
            } catch (IOException ignored) {
                return false;
            }
        }

        private static String sha256Hex(byte[] bytes) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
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

        private static void writeBytesIfChanged(byte[] bytes, File target) throws IOException {
            if (target.isFile() && Arrays.equals(Files.readAllBytes(target.toPath()), bytes)) {
                return;
            }
            writeAtomic(target, bytes);
        }

        private static void writeAtomic(File target, byte[] bytes) throws IOException {
            var parent = target.getParentFile().toPath();
            Files.createDirectories(parent);
            var temp = Files.createTempFile(parent, target.getName() + "-", ".tmp");
            try {
                Files.write(temp, bytes);
                try {
                    Files.move(temp, target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
