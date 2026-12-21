package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Shared execution pipeline invoked by both Maven 3 and Maven 4 jakiri goals
 * ({@code check}, {@code fix}, and {@code baseline}).
 */
@UtilityClass
public final class JakiriMavenRunner {
    public enum Mode {
        CHECK,
        FIX,
        BASELINE
    }

    public record RunResult(int exitCode, boolean failedBuild, String message) {}

    public static RunResult execute(Mode mode, Path rootDir, List<ModuleData> modules, MavenPluginConfig config) {
        if (config.skip()) {
            return new RunResult(0, false, "jakiri: skipped");
        }
        var canonicalRoot = MavenMetadataExtractor.canonicalize(rootDir);
        Path modelDir = null;
        try {
            modelDir = Files.createTempDirectory("jakiri-maven-model-");
            var version = BundledEngineRunner.bundledVersion();
            MavenModelJsonWriter.writeModelDir(modelDir, version, modules);

            var request = buildRequest(mode, canonicalRoot, modelDir, modules, config);
            var outcome = BundledEngineRunner.run(request);
            emitStreams(canonicalRoot, outcome, mode == Mode.CHECK ? config.output() : null);

            if (outcome.exitCode() == 0) {
                return new RunResult(0, false, "");
            }
            if (outcome.exitCode() == 1) {
                if (mode == Mode.FIX || !config.failOnFindings()) {
                    return new RunResult(1, false, "");
                }
                return new RunResult(1, true, "jakiri check failed with findings (exit code 1)");
            }
            return new RunResult(
                    outcome.exitCode(), true, "jakiri execution failed (exit code " + outcome.exitCode() + ")");
        } catch (IOException e) {
            return new RunResult(2, true, "jakiri failed preparing build model: " + e.getMessage());
        } finally {
            if (modelDir != null) {
                deleteRecursivelyQuietly(modelDir);
            }
        }
    }

    private static Request buildRequest(
            Mode mode, Path rootDir, Path modelDir, List<ModuleData> modules, MavenPluginConfig config) {
        var normalizedExcludes = MavenMetadataExtractor.normalizeExcludes(config.exclude(), modules);
        var fixing = mode == Mode.FIX ? new Fixing(true, config.preview(), config.allowDirty()) : Fixing.DISABLED;
        var format = mode == Mode.CHECK ? config.format() : "text";
        var writeBaseline = mode == Mode.BASELINE
                ? (config.writeBaseline() != null ? config.writeBaseline() : "jakiri-baseline.json")
                : (mode == Mode.CHECK ? config.writeBaseline() : null);
        var baseline = writeBaseline != null ? null : config.baseline();

        return Request.builder()
                .projectRoot(rootDir.toString())
                .modelDir(modelDir.toString())
                .format(format)
                .profile(config.profile())
                .ignoreProfiles(MavenMetadataExtractor.splitCsvList(config.ignoreProfiles()))
                .only(MavenMetadataExtractor.splitCsvList(config.only()))
                .ignore(MavenMetadataExtractor.splitCsvList(config.ignore()))
                .exclude(normalizedExcludes)
                .baseline(baseline)
                .writeBaseline(writeBaseline)
                .fixing(fixing)
                .timings(config.timings())
                .build();
    }

    private static void emitStreams(Path rootDir, Outcome outcome, @Nullable String outputFile) throws IOException {
        if (outputFile != null && !outputFile.isBlank() && !outcome.stdout().isEmpty()) {
            var resolved = rootDir.resolve(outputFile).toAbsolutePath().normalize();
            var parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, outcome.stdout(), StandardCharsets.UTF_8);
        } else if (!outcome.stdout().isEmpty()) {
            System.out.print(outcome.stdout());
        }
        if (!outcome.stderr().isEmpty()) {
            System.err.print(outcome.stderr());
        }
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            for (var p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary model directory.
        }
    }
}
