package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.core.ToolError;
import io.github.onemorelint.jakiri.api.Configuration;
import io.github.onemorelint.jakiri.api.Outcome;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import io.github.onemorelint.jakiri.semantic.CompilationException;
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
        Outcome outcome = execute(args, null, null, false);
        if (!outcome.stdout().isEmpty()) {
            System.out.print(outcome.stdout());
        }
        if (!outcome.stderr().isEmpty()) {
            System.err.print(outcome.stderr());
        }
        System.exit(outcome.exitCode());
    }

    public static Outcome execute(
            String[] args,
            String prebuiltModelDir,
            Configuration dslConfig,
            boolean fromPlugin
    ) {
        try {
            return execute(parseArgs(args), prebuiltModelDir, dslConfig, fromPlugin);
        } catch (ToolError te) {
            return new Outcome(EXIT_ERROR, "", "jakiri: " + te.getMessage() + "\n");
        }
    }

    static Outcome execute(
            ParsedCli cli,
            String prebuiltModelDir,
            Configuration dslConfig,
            boolean fromPlugin
    ) {
        try {
            if (cli.showHelp()) {
                return new Outcome(EXIT_CLEAN, helpText(), "");
            }
            if (cli.showVersion()) {
                return new Outcome(EXIT_CLEAN, "jakiri " + Version.CURRENT + "\n", "");
            }

            if (!cli.color().equals("auto") && !cli.color().equals("always") && !cli.color().equals("never")) {
                throw new ToolError("invalid --color `" + cli.color() + "`; expected auto, always, or never");
            }
            if (cli.isFix() && cli.writeBaseline() != null) {
                throw new ToolError("`--write-baseline` is not valid with `jakiri fix`");
            }
            if (cli.baseline() != null && cli.writeBaseline() != null) {
                throw new ToolError("cannot combine `--baseline` and `--write-baseline`");
            }
            if (!cli.isFix() && (cli.dryRun() || cli.allowDirty())) {
                throw new ToolError("`--dry-run` and `--allow-dirty` are only valid with `jakiri fix`");
            }

            Path startPath = Path.of(cli.targetPath() == null ? "." : cli.targetPath());
            Path buildRoot = GradleModelLoader.findBuildRoot(startPath);
            Configuration config = Config.resolve(buildRoot, dslConfig);
            Set<String> selectedRules = Config.selectRules(config, cli.profile(), cli.only(), cli.ignore());
            Set<String> excludedProjects = Config.effectiveExcludes(config, cli.exclude());

            Set<String> baselineFps = null;
            if (cli.baseline() != null) {
                baselineFps = Baseline.readFingerprints(resolvePath(cli.baseline()));
            }

            BuildModel model = prebuiltModelDir != null
                    ? GradleModelLoader.readModelDir(buildRoot, Path.of(prebuiltModelDir), excludedProjects)
                    : GradleModelLoader.loadFromGradle(buildRoot, excludedProjects);

            if (cli.isFix()) {
                Fix.FixSummary summary = Fix.run(
                        buildRoot, model, config, selectedRules, baselineFps, cli.dryRun(), cli.allowDirty()
                );
                String out = Fix.render(summary);
                int code = summary.left().findings().isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
                return new Outcome(code, out, "");
            }

            Analyzer.AnalysisResult res = Analyzer.analyze(
                    model, config, selectedRules, baselineFps, java.util.Map.of(), Set.of()
            );

            if (cli.writeBaseline() != null) {
                Path outPath = resolvePath(cli.writeBaseline());
                int written = Baseline.write(outPath, res.report().findings());
                return new Outcome(EXIT_CLEAN, "",
                        "jakiri: recorded " + written + " finding(s) in " + outPath + "\n");
            }

            var useColor = resolveColor(cli.color());
            var rendered = switch (cli.format()) {
                case "text" -> TextRenderer.render(res.report(), buildRoot, useColor, fromPlugin);
                case "json" -> JsonRenderer.render(res.report());
                case "sarif" -> SarifRenderer.render(res.report());
                default -> throw new ToolError("unknown format `" + cli.format() + "`; expected text, json, or sarif");
            };
            int exit = res.report().findings().isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
            return new Outcome(exit, rendered, "");
        } catch (CompilationException ce) {
            StringBuilder err = new StringBuilder();
            err.append("jakiri: ").append(ce.getMessage()).append('\n');
            for (String e : ce.errors()) {
                err.append("  ").append(e).append('\n');
            }
            err.append("jakiri: fix compiler errors before running jakiri (Java runtime: ")
                    .append(Runtime.version()).append(")\n");
            return new Outcome(EXIT_ERROR, "", err.toString());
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

    record ParsedCli(
            boolean showHelp,
            boolean showVersion,
            boolean isFix,
            String targetPath,
            String format,
            String color,
            String profile,
            List<String> only,
            List<String> ignore,
            List<String> exclude,
            String baseline,
            String writeBaseline,
            boolean dryRun,
            boolean allowDirty
    ) {}

    private static ParsedCli parseArgs(String[] args) {
        if (args.length == 0) {
            return new ParsedCli(true, false, false, null, "text", "auto", null,
                    List.of(), List.of(), List.of(), null, null, false, false);
        }

        boolean showHelp = false;
        boolean showVersion = false;
        boolean isFix = false;
        String targetPath = null;
        String format = "text";
        String color = "auto";
        String profile = null;
        List<String> only = new ArrayList<>();
        List<String> ignore = new ArrayList<>();
        List<String> exclude = new ArrayList<>();
        String baseline = null;
        String writeBaseline = null;
        boolean dryRun = false;
        boolean allowDirty = false;

        int start = 0;
        if (args[0].equals("check")) {
            start = 1;
        } else if (args[0].equals("fix")) {
            isFix = true;
            start = 1;
        } else if (args[0].equals("help")) {
            return new ParsedCli(true, false, false, null, "text", "auto", null,
                    List.of(), List.of(), List.of(), null, null, false, false);
        }

        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("-h") || arg.equals("--help")) {
                showHelp = true;
                continue;
            }
            if (arg.equals("-V") || arg.equals("--version")) {
                showVersion = true;
                continue;
            }
            if (arg.equals("--json")) {
                format = "json";
                continue;
            }
            if (arg.equals("--dry-run")) {
                dryRun = true;
                continue;
            }
            if (arg.equals("--allow-dirty")) {
                allowDirty = true;
                continue;
            }

            String flag = arg;
            String inlineVal = null;
            int eq = arg.indexOf('=');
            if (arg.startsWith("--") && eq > 0) {
                flag = arg.substring(0, eq);
                inlineVal = arg.substring(eq + 1);
            }

            switch (flag) {
                case "--format" -> {
                    String val = inlineVal != null ? inlineVal : nextArg(args, ++i, "--format");
                    format = val;
                }
                case "--color" -> color = inlineVal != null ? inlineVal : nextArg(args, ++i, "--color");
                case "--profile" -> profile = inlineVal != null ? inlineVal : nextArg(args, ++i, "--profile");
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

        return new ParsedCli(
                showHelp, showVersion, isFix, targetPath, format, color, profile,
                only, ignore, exclude, baseline, writeBaseline, dryRun, allowDirty
        );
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
        sb.append("  --profile <slop|architecture|experimental|all>\n");
        sb.append("                                      Rule profile (default: all)\n");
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
        sb.append("Exit codes: 0 clean, 1 findings reported, 2 error\n");
        return sb.toString();
    }
}
