package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkerExecutor;
import org.jspecify.annotations.Nullable;

/**
 * Shared base task for {@code jakiriCheck} and {@code jakiriFix}.
 */
@DisableCachingByDefault(because = "Whole-program jakiri analysis runs fresh over the full build")
public abstract class JakiriTask extends DefaultTask {
    private @Nullable String ruleProfile;
    private List<String> ignoreProfile = new ArrayList<>();
    private List<String> only = new ArrayList<>();
    private List<String> ignore = new ArrayList<>();
    private List<String> exclude = new ArrayList<>();
    private @Nullable String baseline;
    private boolean timings;

    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @Internal
    public abstract Property<String> getProjectRootPath();

    @Internal
    public abstract Property<String> getModelDirPath();

    @Internal
    public abstract Property<String> getJakiriHomePath();

    @Input
    @Optional
    public abstract Property<String> getMaxHeapSize();

    @Input
    @Optional
    public abstract Property<Configuration> getDslConfiguration();

    @Option(option = "rule-profile", description = "Rule profile: slop, architecture, lombok, experimental, or all")
    public void setRuleProfile(@Nullable String profile) {
        this.ruleProfile = profile;
    }

    @Input
    @Optional
    public @Nullable String getRuleProfile() {
        return ruleProfile;
    }

    @Option(option = "ignore-profile", description = "Comma-separated rule profiles to skip")
    public void setIgnoreProfile(List<String> ignoreProfile) {
        this.ignoreProfile = ignoreProfile == null ? List.of() : List.copyOf(ignoreProfile);
    }

    @Input
    public List<String> getIgnoreProfile() {
        return ignoreProfile;
    }

    @Option(option = "only", description = "Comma-separated rules to run")
    public void setOnly(List<String> only) {
        this.only = only == null ? List.of() : List.copyOf(only);
    }

    @Input
    public List<String> getOnly() {
        return only;
    }

    @Option(option = "ignore", description = "Comma-separated rules to skip")
    public void setIgnore(List<String> ignore) {
        this.ignore = ignore == null ? List.of() : List.copyOf(ignore);
    }

    @Input
    public List<String> getIgnore() {
        return ignore;
    }

    @Option(option = "exclude", description = "Comma-separated Gradle project paths to exclude")
    public void setExclude(List<String> exclude) {
        this.exclude = exclude == null ? List.of() : List.copyOf(exclude);
    }

    @Input
    public List<String> getExclude() {
        return exclude;
    }

    @Option(option = "baseline", description = "Path to baseline file")
    public void setBaseline(@Nullable String baseline) {
        this.baseline = baseline;
    }

    @Input
    @Optional
    public @Nullable String getBaseline() {
        return baseline;
    }

    @Option(option = "timings", description = "Print per-phase timing breakdown to stderr")
    public void setTimings(boolean timings) {
        this.timings = timings;
    }

    @Input
    public boolean isTimings() {
        return timings;
    }

    private static final Set<String> WORKER_ENV_KEYS = Set.of(
            "PATH",
            "PATHEXT",
            "SYSTEMROOT",
            "SYSTEMDRIVE",
            "WINDIR",
            "COMSPEC",
            "PROGRAMFILES",
            "PROGRAMFILES(X86)",
            "HOME",
            "USERPROFILE",
            "LOCALAPPDATA",
            "XDG_CACHE_HOME",
            "TMP",
            "TEMP",
            "TMPDIR");

    protected Outcome runEngine(String format, @Nullable String writeBaseline, Fixing fixing) {
        var home = new File(getJakiriHomePath().get());
        var manifest = new File(home, "manifest.txt");
        if (!manifest.isFile()) {
            throw new GradleException("jakiri engine bundle not found at " + home + " (missing manifest.txt)");
        }

        var outcomeFile = createTempOutcomeFile();
        try {
            var req = buildRequest(format, writeBaseline, fixing);
            var workerEnv = forwardedWorkerEnvironment();
            var heap = getMaxHeapSize().getOrElse("2g");
            var queue = getWorkerExecutor()
                    .processIsolation(spec -> spec.forkOptions(fork -> {
                        var args = new ArrayList<String>(List.of("-Xss16m", "-XX:+UseParallelGC"));
                        if (Runtime.version().feature() >= 23) {
                            args.add("--sun-misc-unsafe-memory-access=allow");
                        }
                        fork.jvmArgs(args);
                        fork.setMaxHeapSize(heap);
                        fork.setEnvironment(workerEnv);
                    }));
            queue.submit(JakiriWork.class, p -> {
                p.getRuntimeDir().set(home.getAbsolutePath());
                p.getRequest().set(req);
                p.getOutcomeFile().set(outcomeFile.getAbsolutePath());
            });
            queue.await();

            return RuntimeManifest.readOutcome(outcomeFile.toPath());
        } catch (GradleException e) {
            throw e;
        } catch (Exception e) {
            throw new GradleException("jakiri execution failed: " + e.getMessage(), e);
        } finally {
            try {
                Files.deleteIfExists(outcomeFile.toPath());
            } catch (IOException ignored) {
                // Best-effort cleanup of temporary IPC file.
            }
        }
    }

    private Request buildRequest(String format, @Nullable String writeBaseline, Fixing fixing) {
        return Request.builder()
                .projectRoot(getProjectRootPath().get())
                .modelDir(getModelDirPath().get())
                .format(format)
                .profile(ruleProfile)
                .ignoreProfiles(splitCsv(ignoreProfile))
                .only(splitCsv(only))
                .ignore(splitCsv(ignore))
                .exclude(splitCsv(exclude))
                .baseline(baseline)
                .writeBaseline(writeBaseline)
                .dslConfig(getDslConfiguration().getOrNull())
                .fixing(fixing)
                .timings(timings)
                .build();
    }

    private static Map<String, String> forwardedWorkerEnvironment() {
        var out = new TreeMap<String, String>();
        for (var e : System.getenv().entrySet()) {
            var key = e.getKey();
            if (key == null || e.getValue() == null) {
                continue;
            }
            var upper = key.toUpperCase(Locale.ROOT);
            if (WORKER_ENV_KEYS.contains(upper) || upper.startsWith("JAKIRI_")) {
                out.put(key, e.getValue());
            }
        }
        return out;
    }

    private static File createTempOutcomeFile() {
        try {
            return Files.createTempFile("jakiri-outcome-", ".bin").toFile();
        } catch (IOException e) {
            throw new GradleException("cannot allocate temporary file for jakiri outcome", e);
        }
    }

    protected final void printStreams(Outcome out, @Nullable String outputFile) {
        if (outputFile != null && !outputFile.isBlank() && !out.stdout().isEmpty()) {
            var raw = Path.of(outputFile);
            var resolved = raw.isAbsolute()
                    ? raw
                    : Path.of(getProjectRootPath().get()).resolve(raw).normalize();
            writeTextFile(resolved, out.stdout(), "report");
        } else if (!out.stdout().isEmpty()) {
            System.out.print(out.stdout());
        }
        if (!out.stderr().isEmpty()) {
            System.err.print(out.stderr());
        }
    }

    private static void writeTextFile(Path path, String content, String label) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GradleException("cannot write jakiri " + label + " to " + path, e);
        }
    }

    private static List<String> splitCsv(List<String> raw) {
        var out = new ArrayList<String>();
        if (raw == null) {
            return out;
        }
        for (var item : raw) {
            RuntimeManifest.addCsvEntries(item, out);
        }
        return out;
    }

    @DisableCachingByDefault(because = "Whole-program jakiri analysis checks local build state")
    public abstract static class Check extends JakiriTask {
        private String format = "text";
        private @Nullable String writeBaseline;
        private @Nullable String output;

        @InputDirectory
        @PathSensitive(PathSensitivity.RELATIVE)
        public abstract DirectoryProperty getModelDirectory();

        @InputFiles
        @PathSensitive(PathSensitivity.RELATIVE)
        public abstract ConfigurableFileCollection getSourceInputs();

        @InputFile
        @Optional
        @PathSensitive(PathSensitivity.RELATIVE)
        public abstract RegularFileProperty getBaselineFile();

        @OutputFile
        public abstract RegularFileProperty getStampFile();

        @Option(option = "format", description = "Output format: text, json, or sarif")
        public void setFormat(String format) {
            this.format = format;
        }

        @Input
        public String getFormat() {
            return format;
        }

        @Option(option = "write-baseline", description = "Write current findings to baseline file")
        public void setWriteBaseline(@Nullable String writeBaseline) {
            this.writeBaseline = writeBaseline;
        }

        @Input
        @Optional
        public @Nullable String getWriteBaseline() {
            return writeBaseline;
        }

        @Option(option = "output", description = "Write report to a file instead of console")
        public void setOutput(@Nullable String output) {
            this.output = output;
        }

        @Input
        @Optional
        public @Nullable String getOutput() {
            return output;
        }

        @TaskAction
        public void check() {
            var stampPath = getStampFile().get().getAsFile().toPath();
            var out = runEngine(format, writeBaseline, Fixing.DISABLED);
            printStreams(out, output);
            if (out.exitCode() != 0) {
                try {
                    Files.deleteIfExists(stampPath);
                } catch (IOException ignored) {
                    // Best-effort cleanup of stale check stamp on failure.
                }
                throw new GradleException("jakiri check failed with exit code " + out.exitCode());
            }
            writeTextFile(stampPath, "ok\n", "check stamp");
        }
    }

    @DisableCachingByDefault(because = "jakiriFix mutates source files in place")
    public abstract static class Fix extends JakiriTask {
        private boolean preview;
        private boolean allowDirty;

        @Option(option = "preview", description = "Preview fixes without modifying files")
        public void setPreview(boolean preview) {
            this.preview = preview;
        }

        @Input
        public boolean isPreview() {
            return preview;
        }

        @Option(option = "allow-dirty", description = "Allow running on a dirty git work tree")
        public void setAllowDirty(boolean allowDirty) {
            this.allowDirty = allowDirty;
        }

        @Input
        public boolean isAllowDirty() {
            return allowDirty;
        }

        @TaskAction
        public void fix() {
            var out = runEngine("text", null, new Fixing(true, preview, allowDirty));
            printStreams(out, null);
            if (out.exitCode() > 1) {
                throw new GradleException("jakiri fix failed with exit code " + out.exitCode());
            }
        }
    }
}
