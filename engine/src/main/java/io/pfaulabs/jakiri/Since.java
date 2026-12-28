package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.CompilationException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// The commit where the work tree went apart from a git revision, for `--since`. Checks the project as
/// it was then in a temporary directory, and writes nothing into the repository.
///
/// @param top the top directory of the repository
record Since(String revision, Path top, String commit) {
    /// What a git hook sets for its own repository and index, which would lead astray in another one.
    static final Set<String> GIT_VARIABLES = Set.of(
            "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_PREFIX", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY");

    /// Paths in directories that the build fills by itself, or that belong to other tools.
    private static final Pattern OUTPUT = Pattern.compile("(.*/)?(\\.[^/]*|build|target|node_modules)/.*");

    static Since find(Path buildRoot, String revision) {
        Path top;
        try {
            top = Path.of(git(buildRoot, null, "rev-parse", "--show-toplevel"));
        } catch (ToolError e) {
            throw new ToolError("--since needs a git repository: " + e.getMessage(), e);
        }
        String commit;
        try {
            commit = git(top, null, "rev-parse", "--quiet", "--verify", "--end-of-options", revision + "^{commit}");
        } catch (ToolError e) {
            throw new ToolError(
                    "--since: there is no commit `" + revision + "` here; a shallow clone lacks it until it is"
                            + " fetched, with `fetch-depth: 0` of actions/checkout for example",
                    e);
        }
        try {
            return new Since(revision, top, git(top, null, "merge-base", commit, "HEAD"));
        } catch (ToolError e) {
            throw new ToolError(
                    "--since: `" + revision + "` and HEAD have no commit in common here; a shallow clone may lack it,"
                            + " and `git fetch --unshallow` gets it",
                    e);
        }
    }

    /// The fingerprints of the findings that the build had, by its configuration of today: a rule that has
    /// just been turned on has old findings too.
    ///
    /// @param today the model of the build as it is now
    Set<String> knownFindings(
            BuildModel today, Configuration config, Set<String> selectedRules, Set<String> excludedProjects) {
        try {
            var temp = Files.createTempDirectory(GradleModelCache.tempBaseDir(), "jakiri-since-");
            try {
                // Gradle names a build after its directory if the settings do not.
                var tree = temp.toRealPath()
                        .resolve("tree")
                        .resolve(top.getNameCount() == 0 ? Path.of("root") : top.getFileName());
                var buildRoot = checkOut(today.rootDir(), tree);
                if (!GradleModelLoader.isBuildRoot(buildRoot)) {
                    return Set.of(); // the project is new
                }
                try {
                    var modelDir = temp.resolve("model");
                    GradleModelLoader.writeModel(buildRoot, modelDir, excludedProjects);
                    lendOutputs(today, tree);
                    var model = GradleModelLoader.readModelDir(buildRoot, modelDir, excludedProjects);
                    return Analyzer.fingerprints(model, today.rootDir(), config, selectedRules);
                } catch (CompilationException e) {
                    throw notCheckable(e.getMessage() + "\n  " + String.join("\n  ", e.errors()), tree, e);
                } catch (ToolError e) {
                    throw notCheckable(String.valueOf(e.getMessage()), tree, e);
                }
            } finally {
                delete(temp);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running Gradle model task", e);
        } catch (ToolError | IOException e) {
            throw new ToolError("--since " + revision + ": " + e.getMessage(), e);
        }
    }

    private static ToolError notCheckable(String message, Path tree, RuntimeException cause) {
        return new ToolError(
                "the project cannot be checked as it was then: " + message.replace(tree + File.separator, ""), cause);
    }

    /// Writes the repository as it was to `tree` and returns the directory that `buildRoot` has there.
    ///
    /// Files that git ignores have no history, but a build may need them, such as `local.properties`. The
    /// ones of today stand in for them.
    private Path checkOut(Path buildRoot, Path tree) throws IOException {
        createRepository(tree);
        var index = tree.resolve(".git/index");
        git(top, index, "read-tree", commit);
        git(top, index, "checkout-index", "--all", "--prefix=" + slashes(tree) + "/");

        for (var ignored : entries(
                git(top, null, "ls-files", "-z", "--others", "--ignored", "--exclude-standard", "--directory"))) {
            if (!OUTPUT.matcher(ignored).matches()) {
                copy(Path.of(ignored), tree, true);
            }
        }
        for (var entry : entries(git(top, index, "ls-files", "-z", "--stage"))) {
            if (entry.startsWith("160000 ")) { // a submodule
                copy(Path.of(entry.substring(entry.indexOf('\t') + 1)), tree, true);
            }
        }
        return tree.resolve(git(buildRoot, null, "rev-parse", "--show-prefix")).normalize();
    }

    /// Gives the older state a repository of its own, since many builds ask git for the commit or the last
    /// tag. It reads the objects of the real one.
    private void createRepository(Path tree) throws IOException {
        Files.createDirectories(tree);
        git(tree, null, "init", "--quiet", "--template=");
        var repository = tree.resolve(".git");
        var objects = top.resolve(git(top, null, "rev-parse", "--git-path", "objects"));
        Files.writeString(repository.resolve("objects/info/alternates"), slashes(objects) + "\n");
        var shallow = top.resolve(git(top, null, "rev-parse", "--git-path", "shallow"));
        if (Files.exists(shallow)) {
            Files.copy(shallow, repository.resolve("shallow"));
        }
        var tags = git(top, null, "for-each-ref", "--format=%(objectname) %(refname)", "refs/tags");
        Files.writeString(repository.resolve("packed-refs"), tags.isEmpty() ? "" : tags + "\n");
        Files.writeString(repository.resolve("HEAD"), commit + "\n");
    }

    /// Copies outputs that the model names and the build has not written again: jars of excluded projects,
    /// and sources that somebody generated by hand.
    private void lendOutputs(BuildModel today, Path tree) throws IOException {
        for (var unit : today.units()) {
            for (var path : Stream.of(unit.classpath(), unit.annotationProcessorPath(), unit.generatedDirs())
                    .flatMap(List::stream)
                    .toList()) {
                if (path.startsWith(top) && !Files.exists(tree.resolve(top.relativize(path)))) {
                    copy(top.relativize(path), tree, false);
                }
            }
        }
    }

    /// Copies the files at `name` in the repository that `tree` lacks. Does not follow links to directories, and
    /// leaves out what cannot be read.
    private void copy(Path name, Path tree, boolean withoutOutputs) throws IOException {
        var from = top.resolve(name);
        if (tree.startsWith(from)) {
            return; // the directory for temporary files is an ignored one
        }
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return withoutOutputs
                                && !dir.equals(from)
                                && OUTPUT.matcher(dir.getFileName() + "/").matches()
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                var target = tree.resolve(top.relativize(file)).normalize();
                if (Files.isRegularFile(file)
                        && Files.isReadable(file)
                        && !file.endsWith(".git") // leads from a submodule to the real repository
                        && hasRoom(target, tree)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /// Whether nothing is at `target`, and only real directories are above it in `tree`. The older state may have
    /// a link there, which can lead anywhere, or a file.
    private static boolean hasRoom(Path target, Path tree) {
        return !Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                && Stream.iterate(target.getParent(), dir -> !dir.equals(tree), Path::getParent)
                        .allMatch(dir -> Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                                || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS));
    }

    private static void delete(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException e) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static List<String> entries(String output) {
        return Arrays.stream(output.split("\0", -1))
                .filter(entry -> !entry.isEmpty())
                .toList();
    }

    private static String git(Path dir, @Nullable Path index, String... args) {
        var command = new ArrayList<String>();
        command.add(GitWorktreeGuard.resolveGitExecutable(System.getenv(), System.getProperty("os.name", "")));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(dir.toFile());
        builder.environment().keySet().removeAll(GIT_VARIABLES);
        // Git LFS would download the older files, into the repository.
        builder.environment().put("GIT_LFS_SKIP_SMUDGE", "1");
        if (index != null) {
            builder.environment().put("GIT_INDEX_FILE", index.toString());
        }
        try {
            var process = builder.start();
            var errors = CompletableFuture.supplyAsync(() -> read(process.getErrorStream()));
            var output = read(process.getInputStream());
            var code = process.waitFor();
            if (code != 0) {
                throw new ToolError("git " + args[0] + ": " + (errors.join().strip() + " (exit " + code + ")").strip());
            }
            return output.stripTrailing();
        } catch (IOException e) {
            throw new ToolError("cannot run `" + command.getFirst() + "`: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while running git", e);
        }
    }

    private static String read(InputStream stream) {
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
