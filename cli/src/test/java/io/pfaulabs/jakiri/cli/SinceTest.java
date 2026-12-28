package io.pfaulabs.jakiri.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the command line in a process of its own, with real repositories and builds.
final class SinceTest {
    private static final Pattern FINDING = Pattern.compile("(?m)^\\w+\\[unwired-code]: [^`]*`([^`]+)`");
    private static final String JAVA = "java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }\n";
    private static final String BUILD =
            "plugins { application }\n" + JAVA + "application { mainClass.set(\"demo.Main\") }\n";

    private record Result(int exitCode, String output) {
        List<String> findings() {
            return FINDING.matcher(output).results().map(m -> m.group(1)).toList();
        }
    }

    @TempDir
    private Path dir;

    private Path repo;
    private Path temp;

    @BeforeEach
    void setUp() throws IOException {
        repo = Files.createDirectory(dir.resolve("repo"));
        temp = Files.createDirectory(dir.resolve("temp"));
    }

    @AfterEach
    void leavesNothingBehind() throws IOException {
        try (var left = Files.list(temp)) {
            assertThat(left.filter(p -> p.getFileName().toString().startsWith("jakiri-since")))
                    .isEmpty();
        }
    }

    @Test
    void reportsWhatABranchAdds() throws Exception {
        writeProject(repo);
        write(".gitignore", "build/\n.gradle/\n");
        write("jakiri.toml", "only = [\"long-file\"]\n");
        write("src/main/java/demo/Main.java", main("Used.run();"));
        write("src/main/java/demo/Used.java", "package demo;\nfinal class Used { static void run() {} }\n");
        write("src/main/java/demo/Old.java", "package demo;\nfinal class Old {}\n");
        git("init", "-qb", "main");
        commit();

        // The last call goes away in one file, which leaves the class in the other one unused. The old finding moves,
        // and the rule has just been turned on.
        git("switch", "-qc", "branch");
        write("jakiri.toml", "only = [\"unwired-code\"]\n");
        write("src/main/java/demo/Main.java", main(""));
        write("src/main/java/demo/Old.java", "package demo;\n\n// New lines.\n\nfinal class Old {}\n");
        commit();
        write("src/main/java/demo/Untracked.java", "package demo;\nfinal class Untracked {}\n");
        var status = git("status", "--porcelain", "--ignored");

        var repository = times(repo.resolve(".git"));

        var branch = check(repo, "--since", "main");
        assertThat(branch.findings()).as(branch.output()).containsExactlyInAnyOrder("demo.Used", "demo.Untracked");
        assertThat(branch.output()).contains("2 findings in 2 files (1 not new since main)");
        assertThat(branch.exitCode()).isEqualTo(Main.EXIT_FINDINGS);
        assertThat(times(repo.resolve(".git"))).isEqualTo(repository);

        var uncommitted = check(repo, "--since=HEAD", "--format=json");
        assertThat(uncommitted.output()).contains("\"count\": 1,", "\"baselined\": 0,", "\"preexisting\": 2,");

        // What happens on main later does not count as a change of the branch. A baseline applies too.
        git("stash", "-qu");
        git("switch", "-q", "main");
        Files.delete(repo.resolve("src/main/java/demo/Old.java"));
        commit();
        git("switch", "-q", "branch");
        var baseline = dir.resolve("baseline.json").toString();
        check(repo, "--write-baseline", baseline);
        git("stash", "pop", "-q");
        var later = check(repo, "--since", "main", "--baseline", baseline);
        assertThat(later.findings()).as(later.output()).containsExactly("demo.Untracked");
        assertThat(later.output()).contains("(2 baselined)");

        git("stash", "-qu");
        var clean = check(repo, "--since", "HEAD");
        assertThat(clean.output()).contains("jakiri: no findings (2 not new since HEAD)");
        assertThat(clean.exitCode()).isEqualTo(Main.EXIT_CLEAN);
        git("stash", "pop", "-q");

        assertThat(git("status", "--porcelain", "--ignored").replaceAll("!! (\\.gradle|build)/\n", ""))
                .isEqualTo(status);
    }

    /// The build is below the top of the repository, includes another one, and needs files that git ignores: a
    /// setting, generated sources, sources in the output directory and the jar of an excluded project. It also
    /// asks git for the last tag.
    @Test
    void findsWhatTheBuildNeeds() throws Exception {
        var app = Files.createDirectory(repo.resolve("app"));
        writeProject(app);
        write(".gitignore", "build/\n.gradle/\ngen/\nlocal.properties\n");
        write("lib/settings.gradle.kts", "rootProject.name = \"lib\"\n");
        write("lib/build.gradle.kts", "plugins { `java-library` }\ngroup = \"demo\"\n" + JAVA);
        write("lib/src/main/java/lib/Lib.java", "package lib;\npublic final class Lib {}\n");
        write("app/settings.gradle.kts", """
                includeBuild("../lib")
                include("legacy")
                """);
        write("app/legacy/build.gradle.kts", "plugins { java }\n" + JAVA);
        write("app/legacy/src/main/java/legacy/Legacy.java", "package legacy;\npublic final class Legacy {}\n");
        write("app/build.gradle.kts", BUILD + """
                val needed = file("local.properties").readText()
                version = providers.exec { commandLine("git", "describe", "--tags") }.standardOutput.asText.get().trim()
                check(version == "v1")
                sourceSets.main { java.srcDirs("gen", "build/by-hand") }
                dependencies {
                    implementation("demo:lib")
                    implementation(project(":legacy"))
                }
                """);
        write("app/local.properties", "");
        write("app/gen/demo/Gen.java", "package demo;\nfinal class Gen { static void run() {} }\n");
        write("app/build/by-hand/demo/Hand.java", "package demo;\nfinal class Hand { static void run() {} }\n");
        write("app/src/main/java/demo/Main.java", main("Gen.run(); Hand.run(); new lib.Lib(); new legacy.Legacy();"));
        write("app/src/main/java/demo/Old.java", "package demo;\nfinal class Old {}\n");
        git("init", "-qb", "main");
        commit();
        git("tag", "v1");
        run(app, Map.of(), app.resolve(isWindows() ? "gradlew.bat" : "gradlew").toString(), "-q", ":legacy:jar");
        write("app/src/main/java/demo/New.java", "package demo;\nfinal class New {}\n");

        // A hook of git points these at its own index.
        var hook =
                Map.of("GIT_DIR", ".git", "GIT_INDEX_FILE", repo.resolve("none").toString());
        var result = check(app, hook, "--only=unwired-code", "--exclude=:legacy", "--since", "HEAD");
        assertThat(result.findings()).as(result.output()).containsExactly("demo.New");
        assertThat(result.output()).contains("(1 not new since HEAD)");
    }

    /// The older state has a link and a file where git ignores a directory today.
    @Test
    void writesNothingThroughLinksOfTheOlderState() throws Exception {
        var outside = Files.createDirectory(dir.resolve("outside"));
        writeProject(repo);
        write(".gitignore", "build/\n.gradle/\ngen/\nconf/\n");
        write("src/main/java/demo/Main.java", main(""));
        write("src/main/java/demo/Old.java", "package demo;\nfinal class Old {}\n");
        Files.createSymbolicLink(repo.resolve("gen"), outside);
        write("conf", "");
        git("init", "-qb", "main");
        commit();
        Files.delete(repo.resolve("gen"));
        Files.delete(repo.resolve("conf"));
        commit();
        write("gen/deep/today.txt", "");
        write("conf/today.txt", "");

        var result = check(repo, "--only=unwired-code", "--since", "HEAD^");
        assertThat(result.output()).contains("jakiri: no findings (1 not new since HEAD^)");
        assertThat(outside).isEmptyDirectory();
    }

    @Test
    void allFindingsOfANewProjectAreNew() throws Exception {
        write("README", "");
        git("init", "-qb", "main");
        commit();
        writeProject(repo);
        write("src/main/java/demo/Main.java", main(""));
        write("src/main/java/demo/Fresh.java", "package demo;\nfinal class Fresh {}\n");

        var result = check(repo, "--only=unwired-code", "--since", "HEAD");
        assertThat(result.findings()).as(result.output()).containsExactly("demo.Fresh");
    }

    @Test
    void explainsMistakes() throws Exception {
        writeProject(repo);
        write("src/main/java/demo/Main.java", main("missing();"));
        assertThat(check(repo, "--since", "HEAD").output()).contains("jakiri: --since needs a git repository: ");

        git("init", "-qb", "main");
        commit();
        assertThat(check(repo, "--since", "gone").output()).contains("no commit `gone` here", "`fetch-depth: 0`");
        assertThat(check(repo, "--since", "--all").output()).contains("no commit `--all` here");
        assertThat(check(repo, "--since=").output()).contains("option `--since` requires a value");
        for (var command : List.of(List.of("fix"), List.of("check", "--write-baseline=b.json"))) {
            var args = new ArrayList<>(command);
            args.add("--since=main");
            assertThat(Main.execute(args.toArray(String[]::new), null).stderr())
                    .contains("`--since` only works with a `jakiri check` that reports findings");
        }

        write("src/main/java/demo/Main.java", main(""));
        write("src/main/java/demo/Fresh.java", "package demo;\nfinal class Fresh {}\n");
        var broken = check(repo, "--since", "main");
        assertThat(broken.exitCode()).isEqualTo(Main.EXIT_ERROR);
        assertThat(broken.output())
                .contains("--since main: the project cannot be checked as it was then: javac failed")
                .contains("\n  src/main/java/demo/Main.java:");

        git("switch", "-qf", "--orphan", "lonely");
        commit();
        writeProject(repo);
        assertThat(check(repo, "--since", "main").output()).contains("no commit in common");
    }

    private static String main(String body) {
        return "package demo;\npublic final class Main { public static void main(String[] args) { " + body + " } }\n";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").startsWith("Windows");
    }

    private static Map<Path, FileTime> times(Path root) throws IOException {
        var times = new TreeMap<Path, FileTime>();
        try (var files = Files.walk(root)) {
            for (var file : files.toList()) {
                times.put(file, Files.getLastModifiedTime(file));
            }
        }
        return times;
    }

    private void write(String name, String text) throws IOException {
        var file = repo.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void writeProject(Path root) throws IOException {
        var repoRoot = Path.of(System.getProperty("jakiri.repoRoot"));
        for (var name : List.of(
                "gradlew",
                "gradlew.bat",
                "gradle/wrapper/gradle-wrapper.jar",
                "gradle/wrapper/gradle-wrapper.properties")) {
            var target = root.resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(
                    repoRoot.resolve(name),
                    target,
                    StandardCopyOption.COPY_ATTRIBUTES,
                    StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(root.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n");
        Files.writeString(root.resolve("build.gradle.kts"), BUILD);
    }

    private void commit() throws Exception {
        git("add", "-A");
        git("commit", "-qm", "x", "--allow-empty");
    }

    private String git(String... args) throws Exception {
        var command = new ArrayList<>(
                List.of("git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false"));
        command.addAll(List.of(args));
        var result = run(repo, Map.of(), command.toArray(String[]::new));
        assertThat(result.exitCode()).as(result.output()).isZero();
        return result.output();
    }

    private Result check(Path project, String... args) throws Exception {
        return check(project, Map.of(), args);
    }

    private Result check(Path project, Map<String, String> variables, String... args) throws Exception {
        var environment = new TreeMap<>(variables);
        environment.put("TMPDIR", temp.toString());
        environment.put("JAKIRI_CACHE_DIR", dir.resolve("cache").toString());
        var command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + temp,
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName(),
                "check",
                project.toString()));
        command.addAll(List.of(args));
        return run(project, environment, command.toArray(String[]::new));
    }

    private static Result run(Path directory, Map<String, String> variables, String... command) throws Exception {
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().putAll(variables);
        var process = builder.start();
        var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), output);
    }
}
