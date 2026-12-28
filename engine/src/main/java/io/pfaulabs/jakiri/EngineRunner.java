package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.CompilationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Core execution pipeline shared by the standalone CLI and the isolated Gradle plugin worker.
/// Exit codes: 0 clean (or info-only), 1 warning/error findings reported, 2 error.
@UtilityClass
public final class EngineRunner {
    public static final int EXIT_CLEAN = 0;
    public static final int EXIT_FINDINGS = 1;
    public static final int EXIT_ERROR = 2;

    /// An [Analyzer.AnalysisResult] without the program, which would fill the memory during the check of `--since`.
    private record Checked(Finding.Report report, long extractMs, long analyzeMs) {}

    public static Outcome execute(Request request, boolean useColor, boolean fromPlugin) {
        try {
            var totalStart = System.nanoTime();
            var fixing = request.fixing();
            validateRequest(request, fixing);

            var startPath = Path.of(request.projectRoot() == null ? "." : request.projectRoot());
            var buildRoot = resolveBuildRoot(startPath, request.modelDir() != null);
            var config = Config.resolve(buildRoot, request.dslConfig());
            var selectedRules = Config.selectRules(
                    config, request.profile(), request.ignoreProfiles(), request.only(), request.ignore());
            var excludedProjects = Config.effectiveExcludes(config, request.exclude());
            var baselineFps = request.baseline() != null
                    ? Baseline.readFingerprints(resolvePath(request.baseline(), buildRoot, fromPlugin))
                    : null;
            // A wrong revision should not take a whole check to notice.
            var since = request.since() != null ? Since.find(buildRoot, request.since()) : null;

            var modelStart = System.nanoTime();
            var model = request.modelDir() != null
                    ? GradleModelLoader.readModelDir(buildRoot, Path.of(request.modelDir()), excludedProjects)
                    : GradleModelLoader.loadFromGradle(buildRoot, excludedProjects);
            var modelMs = elapsedMs(modelStart);

            if (fixing.enabled()) {
                var summary = Fix.run(
                        buildRoot, model, config, selectedRules, baselineFps, fixing.dryRun(), fixing.allowDirty());
                var code = summary.left().hasFailureFindings() ? EXIT_FINDINGS : EXIT_CLEAN;
                var stderr = request.timings()
                        ? formatFixTimings(
                                modelMs,
                                summary.timings(),
                                elapsedMs(totalStart),
                                model.units().size())
                        : "";
                return new Outcome(code, Fix.render(summary), stderr);
            }

            var res = check(model, config, selectedRules, baselineFps);

            if (request.writeBaseline() != null) {
                var outPath = resolvePath(request.writeBaseline(), buildRoot, fromPlugin);
                var written = Baseline.write(outPath, res.report().findings());
                var stderr = "jakiri: recorded " + written + " finding(s) in " + outPath + "\n";
                if (request.timings()) {
                    stderr += formatCheckTimings(
                            modelMs,
                            res.extractMs(),
                            res.analyzeMs(),
                            0,
                            elapsedMs(totalStart),
                            model.units().size());
                }
                return new Outcome(EXIT_CLEAN, "", stderr);
            }

            var report = res.report();
            if (since != null && !report.findings().isEmpty()) {
                var known = since.knownFindings(model, config, selectedRules, excludedProjects);
                report = report.since(since.revision(), known);
            }

            var renderStart = System.nanoTime();
            var rendered = renderReport(request.format(), report, buildRoot, useColor, fromPlugin);
            var renderMs = elapsedMs(renderStart);
            var stderr = request.timings()
                    ? formatCheckTimings(
                            modelMs,
                            res.extractMs(),
                            res.analyzeMs(),
                            renderMs,
                            elapsedMs(totalStart),
                            model.units().size())
                    : "";
            var exit = report.hasFailureFindings() ? EXIT_FINDINGS : EXIT_CLEAN;
            return new Outcome(exit, rendered, stderr);
        } catch (CompilationException ce) {
            return new Outcome(EXIT_ERROR, "", formatCompilationError(ce));
        } catch (ToolError te) {
            return new Outcome(EXIT_ERROR, "", "jakiri: " + te.getMessage() + "\n");
        } catch (OutOfMemoryError oom) {
            var hint = fromPlugin
                    ? "jakiri: out of memory; increase heap size (Gradle: `jakiri { maxHeapSize.set(\"8g\") }`, Maven: `MAVEN_OPTS=-Xmx8g`)\n"
                    : "jakiri: out of memory; retry with JAKIRI_OPTS=-Xmx8g\n";
            return new Outcome(EXIT_ERROR, "", hint);
        } catch (Throwable t) {
            var stack = t.getStackTrace();
            var top = stack.length > 0 ? " at " + stack[0] : "";
            return new Outcome(
                    EXIT_ERROR,
                    "",
                    "jakiri: internal error: " + t.getClass().getSimpleName() + ": " + t.getMessage() + top + "\n");
        }
    }

    private static Checked check(
            BuildModel model, Configuration config, Set<String> selectedRules, @Nullable Set<String> baselineFps) {
        var res = Analyzer.analyze(model, config, selectedRules, baselineFps, Map.of(), Set.of());
        return new Checked(res.report(), res.extractMs(), res.analyzeMs());
    }

    private static void validateRequest(Request request, Fixing fixing) {
        if (!request.format().equals("text")
                && !request.format().equals("json")
                && !request.format().equals("sarif")) {
            throw new ToolError("unknown format `" + request.format() + "`; expected text, json, or sarif");
        }
        if (fixing.enabled() && !request.format().equals("text")) {
            throw new ToolError("`--format " + request.format() + "` is not supported with `jakiri fix`");
        }
        if (fixing.enabled() && request.writeBaseline() != null) {
            throw new ToolError("`--write-baseline` is not valid with `jakiri fix`");
        }
        if (request.baseline() != null && request.writeBaseline() != null) {
            throw new ToolError("cannot combine `--baseline` and `--write-baseline`");
        }
        if (request.since() != null && (fixing.enabled() || request.writeBaseline() != null)) {
            throw new ToolError("`--since` only works with a `jakiri check` that reports findings");
        }
        if (!fixing.enabled() && (fixing.dryRun() || fixing.allowDirty())) {
            throw new ToolError("`--dry-run` and `--allow-dirty` are only valid with `jakiri fix`");
        }
    }

    private static String renderReport(
            String format, Finding.Report report, Path buildRoot, boolean useColor, boolean fromPlugin) {
        return switch (format) {
            case "text" -> TextRenderer.render(report, buildRoot, useColor, fromPlugin);
            case "json" -> JsonRenderer.render(report);
            case "sarif" -> SarifRenderer.render(report);
            default -> throw new ToolError("unknown format `" + format + "`; expected text, json, or sarif");
        };
    }

    private static String formatCompilationError(CompilationException ce) {
        var err = new StringBuilder();
        err.append("jakiri: ").append(ce.getMessage()).append('\n');
        for (var e : ce.errors()) {
            err.append("  ").append(e).append('\n');
        }
        err.append("jakiri: fix compiler errors before running jakiri (Java runtime: ")
                .append(Runtime.version())
                .append(")\n");
        return err.toString();
    }

    private static Path resolveBuildRoot(Path startPath, boolean hasPrebuiltModel) {
        if (hasPrebuiltModel) {
            var abs = startPath.toAbsolutePath().normalize();
            if (!Files.isDirectory(abs)) {
                throw new ToolError("path is not an existing directory: " + startPath);
            }
            return abs;
        }
        return GradleModelLoader.findBuildRoot(startPath);
    }

    private static Path resolvePath(String raw, Path buildRoot, boolean fromPlugin) {
        var p = Path.of(raw);
        if (fromPlugin && !p.isAbsolute()) {
            return buildRoot.resolve(p).toAbsolutePath().normalize();
        }
        return p.toAbsolutePath().normalize();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static String formatCheckTimings(
            long modelMs, long extractMs, long analyzeMs, long renderMs, long totalMs, int units) {
        return String.format(
                Locale.ROOT,
                "jakiri timings: model=%dms extract=%dms analyze=%dms render=%dms total=%dms (units=%d)%n",
                modelMs,
                extractMs,
                analyzeMs,
                renderMs,
                totalMs,
                units);
    }

    private static String formatFixTimings(long modelMs, Fix.FixTimings t, long totalMs, int units) {
        var c = t.compileStats();
        var s = t.verifyStats();
        return String.format(
                Locale.ROOT,
                "jakiri timings: model=%dms extract=%dms analyze=%dms verify=%dms "
                        + "(compiles=%d, units=%dp/%df, files=%d/%d, peels=%d, bisects=%d, retries=%d) "
                        + "reextract=%dms (compiles=%d) total=%dms (units=%d)%n",
                modelMs,
                t.extractMs(),
                t.analyzeMs(),
                t.verifyMs(),
                c.diagnoseCompiles(),
                c.partialUnits(),
                c.fullUnits(),
                c.compiledFiles(),
                c.totalFiles(),
                s.peelRounds(),
                s.bisectSplits(),
                s.retriedCandidates(),
                t.reextractMs(),
                c.reextractCompiles(),
                totalMs,
                units);
    }
}
