package io.pfaulabs.jakiri.cli;

import io.pfaulabs.jakiri.EngineRunner;
import io.pfaulabs.jakiri.Version;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.Console;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Thin CLI entry point for `jakiri` (邪切り) — parses flags and delegates execution to
/// [EngineRunner]. Exit codes: 0 clean, 1 findings reported or left after fix, 2 error.
public final class Main {
    static final int EXIT_CLEAN = EngineRunner.EXIT_CLEAN;
    static final int EXIT_FINDINGS = EngineRunner.EXIT_FINDINGS;
    static final int EXIT_ERROR = EngineRunner.EXIT_ERROR;

    private Main() {}

    public static void main(String[] args) {
        var outcome = execute(args, null);
        if (!outcome.stdout().isEmpty()) {
            System.out.print(outcome.stdout());
        }
        if (!outcome.stderr().isEmpty()) {
            System.err.print(outcome.stderr());
        }
        System.exit(outcome.exitCode());
    }

    static Outcome execute(String[] args, @Nullable String prebuiltModelDir) {
        try {
            if (args.length == 0 || args[0].equals("help")) {
                return new Outcome(EXIT_CLEAN, helpText(), "");
            }
            return parseAndExecute(args, prebuiltModelDir);
        } catch (ToolError te) {
            return new Outcome(EXIT_ERROR, "", "jakiri: " + te.getMessage() + "\n");
        }
    }

    private static Outcome parseAndExecute(String[] args, @Nullable String prebuiltModelDir) {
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
        String since = null;
        var dryRun = false;
        var allowDirty = false;
        var timings = false;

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
                case "--timings" -> {
                    timings = true;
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
                case "--ignore-profile" ->
                    addCsv(ignoreProfiles, inlineVal != null ? inlineVal : nextArg(args, ++i, "--ignore-profile"));
                case "--only" -> addCsv(only, inlineVal != null ? inlineVal : nextArg(args, ++i, "--only"));
                case "--ignore" -> addCsv(ignore, inlineVal != null ? inlineVal : nextArg(args, ++i, "--ignore"));
                case "--exclude" -> addCsv(exclude, inlineVal != null ? inlineVal : nextArg(args, ++i, "--exclude"));
                case "--baseline" -> baseline = inlineVal != null ? inlineVal : nextArg(args, ++i, "--baseline");
                case "--write-baseline" ->
                    writeBaseline = inlineVal != null ? inlineVal : nextArg(args, ++i, "--write-baseline");
                case "--since" -> since = inlineVal != null ? inlineVal : nextArg(args, ++i, "--since");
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
            return new Outcome(EXIT_CLEAN, helpText(), "");
        }
        if (showVersion) {
            return new Outcome(EXIT_CLEAN, "jakiri " + Version.CURRENT + "\n", "");
        }
        if (!color.equals("auto") && !color.equals("always") && !color.equals("never")) {
            throw new ToolError("invalid --color `" + color + "`; expected auto, always, or never");
        }
        if (since != null && since.isBlank()) {
            throw new ToolError("option `--since` requires a value");
        }
        var request = Request.builder()
                .projectRoot(targetPath)
                .modelDir(prebuiltModelDir)
                .format(format)
                .profile(profile)
                .ignoreProfiles(ignoreProfiles)
                .only(only)
                .ignore(ignore)
                .exclude(exclude)
                .baseline(baseline)
                .writeBaseline(writeBaseline)
                .since(since)
                .fixing(new Fixing(isFix, dryRun, allowDirty))
                .timings(timings)
                .build();
        return EngineRunner.execute(request, resolveColor(color), false);
    }

    private static String nextArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new ToolError("option `" + flag + "` requires a value");
        }
        return args[idx];
    }

    private static void addCsv(List<String> target, String csv) {
        for (var part : csv.split(",", -1)) {
            var trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                target.add(trimmed);
            }
        }
    }

    private static boolean resolveColor(String mode) {
        return switch (mode) {
            case "always" -> true;
            case "never" -> false;
            default -> {
                var noColor = System.getenv("NO_COLOR");
                if (noColor != null && !noColor.isEmpty()) {
                    yield false;
                }
                var ttyProp = System.getProperty("jakiri.stdout.tty");
                yield ttyProp != null ? Boolean.parseBoolean(ttyProp) : isInteractiveConsole();
            }
        };
    }

    @SuppressWarnings({"SystemConsoleNull", "JavaReflectionMemberAccess"})
    private static boolean isInteractiveConsole() {
        var console = System.console();
        if (console == null) {
            return false;
        }
        try {
            // JDK 22+ returns a non-null Console even when piped; check Console.isTerminal() when present.
            return (boolean) Console.class.getMethod("isTerminal").invoke(console);
        } catch (ReflectiveOperationException ignored) {
            // JDK 21: System.console() != null already implies an interactive terminal.
            return true;
        }
    }

    private static String helpText() {
        var profileList =
                Arrays.stream(Rules.Profile.values()).map(Rules.Profile::id).collect(Collectors.joining("|")) + "|all";
        var rulesBlock = new StringBuilder();
        for (var r : Rules.ALL) {
            rulesBlock.append(
                    String.format("  %-26s [%-12s] %s%n", r.name(), r.profile().id(), r.summary()));
        }
        return """
                jakiri %s (邪切り) — whole-program deterministic Java linter against AI slop

                Usage:
                  jakiri check [<path>] [options]
                  jakiri fix   [<path>] [options] [--dry-run] [--allow-dirty]

                Options:
                  --format <text|json|sarif>          Output format (default: text; alias: --json)
                  --color <auto|always|never>         ANSI color output (default: auto)
                  --profile <%s>
                                                      Rule profile (default: all)
                  --ignore-profile <profile,...>      Skip all rules in the listed profile(s)
                  --only <rule,...>                   Run only the listed rules
                  --ignore <rule,...>                 Skip the listed rules
                  --exclude <module,...>              Exclude Gradle modules (e.g. :legacy)
                  --since <revision>                  Report only what is new since the branch left the git
                                                      revision, e.g. origin/main; HEAD is the last commit
                  --baseline <file>                   Hide findings recorded in baseline
                  --write-baseline <file>             Record current findings to baseline and exit 0
                  --dry-run                           Preview `jakiri fix` without modifying files
                  --allow-dirty                       Allow `jakiri fix` on a dirty git tree
                  --timings                           Print per-phase timing breakdown to stderr
                  -V, --version                       Print version
                  -h, --help                          Print this help

                Rules:
                %s
                Config: jakiri.toml at Gradle build root (or `jakiri { }` in settings.gradle(.kts))
                Suppress: // jakiri-ignore[<rule>]: <reason>  |  // jakiri-ignore-file[<rule>]: <reason>
                Exit codes: 0 clean (or info-only), 1 warning/error findings reported, 2 error
                """.formatted(Version.CURRENT, profileList, rulesBlock);
    }
}
