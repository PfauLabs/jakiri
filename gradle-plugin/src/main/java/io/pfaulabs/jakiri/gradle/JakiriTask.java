package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/**
 * Shared base task for {@code jakiriCheck} and {@code jakiriFix}.
 */
@DisableCachingByDefault(because = "Whole-program jakiri analysis runs fresh over the full build")
public abstract class JakiriTask extends DefaultTask {
    private String ruleProfile;
    private List<String> ignoreProfile = new ArrayList<>();
    private List<String> only = new ArrayList<>();
    private List<String> ignore = new ArrayList<>();
    private List<String> exclude = new ArrayList<>();
    private String baseline;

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
    public abstract Property<Configuration> getDslConfiguration();

    @Option(option = "rule-profile", description = "Rule profile: slop, architecture, lombok, experimental, or all")
    public void setRuleProfile(String profile) {
        this.ruleProfile = profile;
    }

    @Input
    @Optional
    public String getRuleProfile() {
        return ruleProfile;
    }

    @Option(option = "ignore-profile", description = "Comma-separated rule profiles to skip")
    public void setIgnoreProfile(List<String> ignoreProfile) {
        this.ignoreProfile = ignoreProfile;
    }

    @Input
    public List<String> getIgnoreProfile() {
        return ignoreProfile;
    }

    @Option(option = "only", description = "Comma-separated rules to run")
    public void setOnly(List<String> only) {
        this.only = only;
    }

    @Input
    public List<String> getOnly() {
        return only;
    }

    @Option(option = "ignore", description = "Comma-separated rules to skip")
    public void setIgnore(List<String> ignore) {
        this.ignore = ignore;
    }

    @Input
    public List<String> getIgnore() {
        return ignore;
    }

    @Option(option = "exclude", description = "Comma-separated Gradle project paths to exclude")
    public void setExclude(List<String> exclude) {
        this.exclude = exclude;
    }

    @Input
    public List<String> getExclude() {
        return exclude;
    }

    @Option(option = "baseline", description = "Path to baseline file")
    public void setBaseline(String baseline) {
        this.baseline = baseline;
    }

    @Input
    @Optional
    public String getBaseline() {
        return baseline;
    }

    protected Outcome runEngine(String format, String writeBaseline, Fixing fixing) {
        File home = new File(getJakiriHomePath().get());
        File cpJar = new File(home, "lib/jakiri-classpath.jar");
        if (!cpJar.isFile()) {
            throw new GradleException("jakiri distribution not found at " + home
                    + " (missing lib/jakiri-classpath.jar)");
        }

        File outcomeFile;
        try {
            outcomeFile = Files.createTempFile("jakiri-outcome-", ".bin").toFile();
        } catch (IOException e) {
            throw new GradleException("cannot allocate temporary file for jakiri outcome", e);
        }

        try {
            Request req = new Request(
                    getProjectRootPath().get(),
                    getModelDirPath().get(),
                    format,
                    ruleProfile,
                    splitCsv(ignoreProfile),
                    splitCsv(only),
                    splitCsv(ignore),
                    splitCsv(exclude),
                    baseline,
                    writeBaseline,
                    getDslConfiguration().getOrNull(),
                    fixing
            );

            WorkQueue queue = getWorkerExecutor().processIsolation(spec -> {
                spec.forkOptions(fork -> {
                    fork.jvmArgs("-Xss16m", "-XX:+UseParallelGC");
                    fork.setMaxHeapSize("2g");
                });
            });
            queue.submit(JakiriWork.class, p -> {
                p.getClasspathJar().set(cpJar.getAbsolutePath());
                p.getRequest().set(req);
                p.getOutcomeFile().set(outcomeFile.getAbsolutePath());
            });
            queue.await();

            try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(outcomeFile))) {
                return (Outcome) ois.readObject();
            }
        } catch (Exception e) {
            throw new GradleException("jakiri execution failed: " + e.getMessage(), e);
        } finally {
            outcomeFile.delete();
        }
    }

    private static List<String> splitCsv(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String item : raw) {
            for (String part : item.split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    @DisableCachingByDefault(because = "Whole-program jakiri analysis checks local build state")
    public abstract static class Check extends JakiriTask {
        private String format = "text";
        private String writeBaseline;
        private String output;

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
        public void setWriteBaseline(String writeBaseline) {
            this.writeBaseline = writeBaseline;
        }

        @Input
        @Optional
        public String getWriteBaseline() {
            return writeBaseline;
        }

        @Option(option = "output", description = "Write report to a file instead of console")
        public void setOutput(String output) {
            this.output = output;
        }

        @Input
        @Optional
        public String getOutput() {
            return output;
        }

        @TaskAction
        public void check() {
            Path stampPath = getStampFile().get().getAsFile().toPath();
            Outcome out = runEngine(format, writeBaseline, new Fixing(false, false, false));
            if (output != null && !output.isBlank() && !out.stdout().isEmpty()) {
                try {
                    Path p = Path.of(output);
                    if (p.getParent() != null) Files.createDirectories(p.getParent());
                    Files.writeString(p, out.stdout(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new GradleException("cannot write jakiri report to " + output, e);
                }
            } else if (!out.stdout().isEmpty()) {
                System.out.print(out.stdout());
            }
            if (!out.stderr().isEmpty()) {
                System.err.print(out.stderr());
            }
            if (out.exitCode() != 0) {
                try {
                    Files.deleteIfExists(stampPath);
                } catch (IOException ignored) {
                }
                throw new GradleException("jakiri check failed with exit code " + out.exitCode());
            }
            try {
                if (stampPath.getParent() != null) {
                    Files.createDirectories(stampPath.getParent());
                }
                Files.writeString(stampPath, "ok\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new GradleException("cannot write jakiri check stamp to " + stampPath, e);
            }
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
            Outcome out = runEngine("text", null, new Fixing(true, preview, allowDirty));
            if (!out.stdout().isEmpty()) {
                System.out.print(out.stdout());
            }
            if (!out.stderr().isEmpty()) {
                System.err.print(out.stderr());
            }
            if (out.exitCode() > 1) {
                throw new GradleException("jakiri fix failed with exit code " + out.exitCode());
            }
        }
    }
}
