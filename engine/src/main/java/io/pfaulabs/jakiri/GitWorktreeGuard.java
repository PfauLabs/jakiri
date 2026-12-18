package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.experimental.UtilityClass;

/**
 * Verifies that {@code jakiri fix} operates on a clean, tracked Git working tree (unless
 * {@code --allow-dirty} is specified) and locates the {@code git} executable across platforms.
 */
@UtilityClass
final class GitWorktreeGuard {

    private record GitResult(int exitCode, String output) {}

    static void requireCleanTree(Path projectRoot) {
        var git = resolveGitExecutable(System.getenv(), System.getProperty("os.name", ""));
        try {
            var status = runGit(git, projectRoot, "status", "--porcelain", "--untracked-files=no", "--", ".");
            if (status.exitCode() != 0) {
                throw new ToolError("`jakiri fix` refuses to edit files outside a clean git work tree "
                        + "(pass `--allow-dirty` to override)");
            }
            if (!status.output().isBlank()) {
                throw new ToolError("`jakiri fix` refuses to edit a dirty git work tree; "
                        + "commit or stash tracked changes first, or pass `--allow-dirty`");
            }
            var ignored = runGit(git, projectRoot, "check-ignore", "-q", ".");
            if (ignored.exitCode() == 0) {
                throw new ToolError("`jakiri fix` refuses to edit a git-ignored directory (pass `--allow-dirty` to override)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while checking git status", e);
        } catch (IOException e) {
            throw new ToolError("`jakiri fix` requires `git` to verify a clean work tree, but could not run `"
                    + git + "`: " + e.getMessage()
                    + " (ensure git is on PATH, set `JAKIRI_GIT`, or pass `--allow-dirty` to skip the clean-tree check)", e);
        }
    }

    private static GitResult runGit(String git, Path projectRoot, String... args)
            throws IOException, InterruptedException {
        var cmd = new ArrayList<String>(args.length + 3);
        cmd.add(git);
        cmd.add("-C");
        cmd.add(projectRoot.toString());
        cmd.addAll(List.of(args));
        var proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try {
            var out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new GitResult(proc.waitFor(), out);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            throw e;
        }
    }

    static String resolveGitExecutable(Map<String, String> env, String osName) {
        var explicit = envLookupIgnoreCase(env, "JAKIRI_GIT");
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        var isWindows = osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
        if (!isWindows) {
            return "git";
        }
        var pathEnv = envLookupIgnoreCase(env, "PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (var rawEntry : pathEnv.split(";")) {
                var entry = stripSurroundingQuotes(rawEntry.trim());
                if (entry.isEmpty()) {
                    continue;
                }
                for (var candidate : List.of("git.exe", "git.cmd", "git.bat")) {
                    var found = probeExecutable(entry, candidate);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        for (var fallback : windowsGitFallbackPaths(env)) {
            var found = probeRegularFile(fallback);
            if (found != null) {
                return found;
            }
        }
        return "git";
    }

    private static List<String> windowsGitFallbackPaths(Map<String, String> env) {
        var paths = new ArrayList<String>();
        paths.add("C:\\Program Files\\Git\\cmd\\git.exe");
        paths.add("C:\\Program Files\\Git\\bin\\git.exe");
        paths.add("C:\\Program Files (x86)\\Git\\cmd\\git.exe");
        var localAppData = envLookupIgnoreCase(env, "LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            paths.add(localAppData.trim() + "\\Programs\\Git\\cmd\\git.exe");
        }
        var userProfile = envLookupIgnoreCase(env, "USERPROFILE");
        if (userProfile != null && !userProfile.isBlank()) {
            paths.add(userProfile.trim() + "\\scoop\\shims\\git.exe");
        }
        return paths;
    }

    private static String envLookupIgnoreCase(Map<String, String> env, String targetKey) {
        if (env == null) {
            return null;
        }
        var direct = env.get(targetKey);
        if (direct != null) {
            return direct;
        }
        for (var e : env.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(targetKey)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String stripSurroundingQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static String probeExecutable(String dir, String name) {
        try {
            var p = Path.of(dir, name);
            return Files.isRegularFile(p) ? p.toString() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static String probeRegularFile(String rawPath) {
        try {
            var p = Path.of(rawPath);
            return Files.isRegularFile(p) ? p.toString() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }
}
