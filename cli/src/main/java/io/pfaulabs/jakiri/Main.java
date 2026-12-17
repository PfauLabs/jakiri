package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.CompilationException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * CLI entry point for {@code jakiri} (邪切り) — whole-program deterministic Java linter against AI slop.
 * Exit codes: 0 clean, 1 findings reported or left after fix, 2 error.
 */
public final class Main {
    public static final int EXIT_CLEAN = 0;
    public static final int EXIT_FINDINGS = 1;
    public static final int EXIT_ERROR = 2;

    private Main() {}

    public static void main(String[] args) {
        Outcome outcome = execute(args, null);
        if (!outcome.stdout().isEmpty()) {
            System.out.print(outcome.stdout());
        }
        if (!outcome.stderr().isEmpty()) {
            System.err.print(outcome.stderr());
        }
        System.exit(outcome.exitCode());
    }

    private record ParsedCli(Outcome immediateOutcome, Request request, boolean useColor) {}

    static Outcome execute(String[] args, String prebuiltModelDir) {
        try {
            var parsed = parseCliArgs(args, prebuiltModelDir);
            if (parsed.immediateOutcome() != null) {
                return parsed.immediateOutcome();
            }
            return execute(parsed.request(), parsed.useColor(), false);
        } catch (ToolError te) {
            return new Outcome(EXIT_ERROR, "", "jakiri: " + te.getMessage() + "\n");
        }
    }

    private static ParsedCli parseCliArgs(String[] args, String prebuiltModelDir) {
        if (args.length == 0 || args[0].equals("help")) {
            return new ParsedCli(new Outcome(EXIT_CLEAN, helpText(), ""), null, false);
        }

        var showHelp = false;
        var showVersion = false;
        var isFix = args[0].equals("fix");
        var start = (args[0].equals("check") || isFix) ? 1 : 0;
        String targetPath = null;
        var format = "text";
        var color = "auto";
        String profile = null;
        var ignoreProfiles = new ArrayList<String>();
        var only = new ArrayList<String>();
        var ignore = new ArrayList<String>();
        var exclude = new ArrayList<String>();
        String baseline = null;
        String writeBaseline = null;
        var dryRun = false;
        var allowDirty = false;

        for (var i = start; i < args.length; i++) {
            var arg = args[i];
            switch (arg) {
                case "-h", "--help" -> {
                    showHelp = true;
                    continue;
                }
                case "-V", "--version" -> {
                    showVersion = true;
                    continue;
                }
                case "--json" -> {
                    format = "json";
                    continue;
                }
                case "--dry-run" -> {
                    dryRun = true;
                    continue;
                }
                case "--allow-dirty" -> {
                    allowDirty = true;
                    continue;
                }
                default -> {}
            }

            var eq = arg.startsWith("--") ? arg.indexOf('=') : -1;
            var flag = eq > 0 ? arg.substring(0, eq) : arg;
            var inlineVal = eq > 0 ? arg.substring(eq + 1) : null;

            switch (flag) {
                case "--format" -> format = inlineVal != null ? inlineVal : nextArg(args, ++i, "--format");
                case "--color" -> color = inlineVal != null ? inlineVal : nextArg(args, ++i, "--color");
                case "--profile" -> profile = inlineVal != null ? inlineVal : nextArg(args, ++i, "--profile");
                case "--ignore-profile" -> addCsv(ignoreProfiles, inlineVal != null ? inlineVal : nextArg(args, ++i, "--ignore-profile"));
                case "--only" -> addCsv(only, inlineVal != null ? inlineVal : nextArg(args, ++i, "--only"));
                case "--ignore" -> addCsv(ignore, inlineVal != null ? inlineVal : nextArg(args, ++i, "--ignore"));
                case "--exclude" -> addCsv(exclude, inlineVal != null ? inlineVal : nextArg(args, ++i, "--exclude"));
                case "--baseline" -> baseline = inlineVal != null ? inlineVal : nextArg(args, ++i, "--baseline");
                case "--write-baseline" -> writeBaseline = inlineVal != null ? inlineVal : nextArg(args, ++i, "--write-baseline");
                default -> {
                    if (arg.startsWith("-")) {
                        throw new ToolError("unknown option `" + arg + "` (run `jakiri --help` for usage)");
                    }
                    if (targetPath != null) {
                        throw new ToolError("unexpected extra positional argument `" + arg + "`");
                    }
                    targetPath = arg;
                }
            }
        }

        if (showHelp) {
            return new ParsedCli(new Outcome(EXIT_CLEAN, helpText(), ""), null, false);
        }
        if (showVersion) {
            return new ParsedCli(new Outcome(EXIT_CLEAN, "jakiri " + Version.CURRENT + "\n", ""), null, false);
        }
        if (!color.equals("auto") && !color.equals("always") && !color.equals("never")) {
            throw new ToolError("invalid --color `" + color + "`; expected auto, always, or never");
        }

        var request = new Request(
                targetPath, prebuiltModelDir, format, profile, ignoreProfiles,
                only, ignore, exclude, baseline, writeBaseline, null,
                new Fixing(isFix, dryRun, allowDirty)
        );
        return new ParsedCli(null, request, resolveColor(color));
    }

    static Outcome execute(Request request, boolean useColor, boolean fromPlugin) {
        try {
            var fixing = request.fixing() != null ? request.fixing() : new Fixing(false, false, false);
            validateRequest(request, fixing);

            var startPath = Path.of(request.projectRoot() == null ? "." : request.projectRoot());
            var buildRoot = GradleModelLoader.findBuildRoot(startPath);
            var config = Config.resolve(buildRoot, request.dslConfig());
            var selectedRules = Config.selectRules(
                    config, request.profile(),
                    request.ignoreProfiles() != null ? request.ignoreProfiles() : List.of(),
                    request.only(), request.ignore()
            );
            var excludedProjects = Config.effectiveExcludes(config, request.exclude());
            var baselineFps = request.baseline() != null
                    ? Baseline.readFingerprints(resolvePath(request.baseline()))
                    : null;

            var model = request.modelDir() != null
                    ? GradleModelLoader.readModelDir(buildRoot, Path.of(request.modelDir()), excludedProjects)
                    : GradleModelLoader.loadFromGradle(buildRoot, excludedProjects);

            if (fixing.enabled()) {
                var summary = Fix.run(
                        buildRoot, model, config, selectedRules, baselineFps, fixing.dryRun(), fixing.allowDirty()
                );
                var code = summary.left().hasFailureFindings() ? EXIT_FINDINGS : EXIT_CLEAN;
                return new Outcome(code, Fix.render(summary), "");
            }

            var res = Analyzer.analyze(
                    model, config, selectedRules, baselineFps, java.util.Map.of(), Set.of()
            );

            if (request.writeBaseline() != null) {
                var outPath = resolvePath(request.writeBaseline());
                var written = Baseline.write(outPath, res.report().findings());
                return new Outcome(EXIT_CLEAN, "",
                        "jakiri: recorded " + written + " finding(s) in " + outPath + "\n");
            }

            var rendered = renderReport(request.format(), res.report(), buildRoot, useColor, fromPlugin);
            var exit = res.report().hasFailureFindings() ? EXIT_FINDINGS : EXIT_CLEAN;
            return new Outcome(exit, rendered, "");
        } catch (CompilationException ce) {
            return new Outcome(EXIT_ERROR, "", formatCompilationError(ce));
        } catch (ToolError te) {
            return new Outcome(EXIT_ERROR, "", "jakiri: " + te.getMessage() + "\n");
        } catch (OutOfMemoryError oom) {
            return new Outcome(EXIT_ERROR, "",
                    "jakiri: out of memory; retry with JAKIRI_OPTS=-Xmx8g\n");
        } catch (Throwable t) {
            return new Outcome(EXIT_ERROR, "",
                    "jakiri: internal error: " + t.getClass().getSimpleName() + ": " + t.getMessage() + "\n");
        }
    }

    private static void validateRequest(Request request, Fixing fixing) {
        if (fixing.enabled() && request.writeBaseline() != null) {
            throw new ToolError("`--write-baseline` is not valid with `jakiri fix`");
        }
        if (request.baseline() != null && request.writeBaseline() != null) {
            throw new ToolError("cannot combine `--baseline` and `--write-baseline`");
        }
        if (!fixing.enabled() && (fixing.dryRun() || fixing.allowDirty())) {
            throw new ToolError("`--dry-run` and `--allow-dirty` are only valid with `jakiri fix`");
        }
    }

    private static String renderReport(
            String format,
            io.pfaulabs.jakiri.core.Finding.Report report,
            Path buildRoot,
            boolean useColor,
            boolean fromPlugin
    ) {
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
                .append(Runtime.version()).append(")\n");
        return err.toString();
    }

    private static String nextArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new ToolError("option `" + flag + "` requires a value");
        }
        return args[idx];
    }

    private static void addCsv(List<String> target, String csv) {
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                target.add(trimmed);
            }
        }
    }

    private static Path resolvePath(String raw) {
        return Path.of(raw).toAbsolutePath().normalize();
    }

    private static boolean resolveColor(String mode) {
        if ("always".equals(mode)) return true;
        if ("never".equals(mode)) return false;
        String noColor = System.getenv("NO_COLOR");
        if (noColor != null && !noColor.isEmpty()) {
            return false;
        }
        String ttyProp = System.getProperty("jakiri.stdout.tty");
        if (ttyProp != null) {
            return Boolean.parseBoolean(ttyProp);
        }
        return System.console() != null;
    }

    static String helpText() {
        StringBuilder sb = new StringBuilder();
        sb.append("jakiri ").append(Version.CURRENT).append(" (邪切り) — whole-program deterministic Java linter against AI slop\n\n");
        sb.append("Usage:\n");
        sb.append("  jakiri check [<path>] [options]\n");
        sb.append("  jakiri fix   [<path>] [options] [--dry-run] [--allow-dirty]\n\n");
        sb.append("Options:\n");
        sb.append("  --format <text|json|sarif>          Output format (default: text)\n");
        sb.append("  --color <auto|always|never>         ANSI color output (default: auto)\n");
        sb.append("  --profile <slop|architecture|lombok|experimental|all>\n");
        sb.append("                                      Rule profile (default: all)\n");
        sb.append("  --ignore-profile <profile,...>      Skip all rules in the listed profile(s)\n");
        sb.append("  --only <rule,...>                   Run only the listed rules\n");
        sb.append("  --ignore <rule,...>                 Skip the listed rules\n");
        sb.append("  --exclude <module,...>              Exclude Gradle modules (e.g. :legacy)\n");
        sb.append("  --baseline <file>                   Hide findings recorded in baseline\n");
        sb.append("  --write-baseline <file>             Record current findings to baseline and exit 0\n");
        sb.append("  --dry-run                           Preview `jakiri fix` without modifying files\n");
        sb.append("  --allow-dirty                       Allow `jakiri fix` on a dirty git tree\n");
        sb.append("  -V, --version                       Print version\n");
        sb.append("  -h, --help                          Print this help\n\n");
        sb.append("Rules:\n");
        for (Rules.Rule r : Rules.ALL) {
            sb.append(String.format("  %-26s [%-12s] %s%n", r.name(), r.profile().id(), r.summary()));
        }
        sb.append("\nConfig: jakiri.toml at Gradle build root (or `jakiri { }` in settings.gradle(.kts))\n");
        sb.append("Suppress: // jakiri-ignore[<rule>]: <reason>  |  // jakiri-ignore-file[<rule>]: <reason>\n");
        sb.append("Exit codes: 0 clean (or info-only), 1 warning/error findings reported, 2 error\n");
        return sb.toString();
    }
}
