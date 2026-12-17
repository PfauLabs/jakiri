package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.singleUnitModel;
import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FixTest {

    @Test
    void fixesUnwiredWriteOnlyNullableAndPreservesCrlfAndBom(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Nullable.java"), "package demo; public @interface Nullable {}\n");
        var deadFile = src.resolve("DeadClass.java");
        Files.writeString(deadFile, "package demo;\nclass DeadClass { void unused() {} }\n");

        var appFile = src.resolve("App.java");
        var crlfBom = "\uFEFFpackage demo;\r\n"
                + "public class App {\r\n"
                + "    private int deadCounter = 0;\r\n"
                + "    // jakiri-ignore[unwired-code]: stale comment\r\n"
                + "    public static void main(String[] args) {\r\n"
                + "        new App().run(\"hi\");\r\n"
                + "    }\r\n"
                + "    void run(@Nullable String msg) {\r\n"
                + "        deadCounter = 1;\r\n"
                + "        System.out.println(msg);\r\n"
                + "    }\r\n"
                + "}\r\n";
        Files.writeString(appFile, crlfBom, StandardCharsets.UTF_8);

        var model = singleUnitModel(dir);
        var rules = Set.of("unwired-code", "write-only-state", "overwide-contract");

        var dry = Fix.run(dir, model, Configuration.EMPTY, rules, null, true, true);
        assertThat(dry.dryRun()).isTrue();
        assertThat(dry.fixedFindings()).isEqualTo(3);
        assertThat(dry.removedSuppressions()).isEqualTo(1);
        assertThat(Fix.render(dry)).contains("would fix 3 findings", "would remove 1 unused suppression");
        assertThat(deadFile).exists();
        assertThat(Files.readString(appFile, StandardCharsets.UTF_8)).isEqualTo(crlfBom);

        var applied = Fix.run(dir, model, Configuration.EMPTY, rules, null, false, true);
        assertThat(applied.fixedFindings()).isEqualTo(3);
        assertThat(applied.removedSuppressions()).isEqualTo(1);
        assertThat(Fix.render(applied)).contains("fixed 3 findings", "removed 1 unused suppression");
        assertThat(applied.left().findings())
                .allSatisfy(f -> assertThat(f.pos().file())
                        .doesNotEndWith("App.java")
                        .doesNotEndWith("DeadClass.java"));
        assertThat(deadFile).doesNotExist();

        var after = Files.readString(appFile, StandardCharsets.UTF_8);
        assertThat(after)
                .startsWith("\uFEFF")
                .contains("\r\n")
                .doesNotContain("deadCounter", "@Nullable", "jakiri-ignore");
    }

    @Test
    void enforcesCleanGitTreeAndAllowsCommittedRepoWithoutAllowDirty(@TempDir Path dir) throws Exception {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        var appFile = src.resolve("App.java");
        Files.writeString(appFile, """
                package demo;
                public class App {
                    public static void main(String[] args) {}
                    static void unusedMethod() {}
                }
                """);
        var model = singleUnitModel(dir);

        // Outside git repo -> refused without --allow-dirty
        assertThatThrownBy(() -> Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, false))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("git work tree");

        // Initialize git repo and commit cleanly
        runGit(dir, "init");
        runGit(dir, "config", "user.email", "test@example.com");
        runGit(dir, "config", "user.name", "Test");
        runGit(dir, "add", ".");
        runGit(dir, "commit", "-m", "initial");

        // Modify tracked file -> dirty tree refused without --allow-dirty
        Files.writeString(appFile, Files.readString(appFile) + "// dirty\n");
        assertThatThrownBy(() -> Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, false))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("dirty git work tree");

        // Commit clean state -> fix succeeds WITHOUT --allow-dirty
        runGit(dir, "add", ".");
        runGit(dir, "commit", "-m", "clean");
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, false);
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(summary.left().findings()).isEmpty();
    }

    @Test
    void bisectsOutBreakingEditWhileKeepingValidFixes(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        // DeadA and DeadB reference each other, and DeadC is imported in Main (so deleting DeadC
        // breaks Main's unused single-type import, while deleting DeadA's standalone dead method succeeds).
        Files.writeString(src.resolve("DeadHelper.java"), """
                package demo;
                public class DeadHelper {}
                """);
        Files.writeString(src.resolve("App.java"), """
                package demo;
                import demo.DeadHelper;
                public class App {
                    public static void main(String[] args) {}
                    static void safeDeadMethod() {}
                }
                """);

        var model = singleUnitModel(dir);
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, true);

        // safeDeadMethod must be deleted while DeadHelper (whose deletion breaks `import demo.DeadHelper;`)
        // is bisected out and reported in `broken`.
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(summary.broken())
                .hasSize(1)
                .first()
                .satisfies(b -> assertThat(b.label()).contains("DeadHelper"));
        assertThat(Fix.render(summary)).contains("the fix broke the build");
        assertThat(Files.readString(src.resolve("App.java"))).doesNotContain("safeDeadMethod");
        assertThat(src.resolve("DeadHelper.java")).exists();
    }

    @Test
    void narrowsOverwideVisibilityToPrivateAndPackagePrivate(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        var helperFile = src.resolve("Helper.java");
        Files.writeString(helperFile, """
                package demo;
                public class Helper {
                    public static int compute(int x) { return scale(x); }
                    public static int scale(int x) { return x * 2; }
                }
                """);
        Files.writeString(src.resolve("App.java"), """
                package demo;
                public class App {
                    public static void main(String[] args) {
                        System.out.println(Helper.compute(5));
                    }
                }
                """);

        var model = singleUnitModel(dir);
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("overwide-visibility"), null, false, true);

        assertThat(summary.fixedFindings()).isEqualTo(3);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.left().findings()).isEmpty();
        var after = Files.readString(helperFile);
        assertThat(after)
                .contains("\nclass Helper {")
                .contains("static int compute(int x)")
                .contains("private static int scale(int x)");
    }

    @Test
    void preservesUnrelatedBlankLinesWhenFixingFindings(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        var mapperFile = src.resolve("CandidateMapper.java");
        Files.writeString(mapperFile, """
                package demo;

                public class CandidateMapper {

                    public static String live() {
                        return "ok";
                    }

                    static class Nested {
                        static void deadOne() {}
                        static void deadTwo() {}
                        static String keep() { return "k"; }
                    }
                }
                """);
        var narrowedFile = src.resolve("NarrowMe.java");
        Files.writeString(narrowedFile, """
                package demo;

                public class NarrowMe {

                    public static String ping() {
                        return "pong";
                    }

                }
                """);
        Files.writeString(src.resolve("App.java"), """
                package demo;

                public class App {
                    public static void main(String[] args) {
                        System.out.println(CandidateMapper.live() + CandidateMapper.Nested.keep() + NarrowMe.ping());
                    }
                }
                """);

        var model = singleUnitModel(dir);
        var summary = Fix.run(
                dir, model, Configuration.EMPTY, Set.of("unwired-code", "overwide-visibility"), null, false, true
        );
        assertThat(summary.broken()).isEmpty();

        // Intentional blank line after `CandidateMapper {` must stay untouched when only Nested's methods are deleted.
        var mapperAfter = Files.readString(mapperFile);
        assertThat(mapperAfter)
                .contains("class CandidateMapper {\n\n    static String live()")
                .doesNotContain("deadOne", "deadTwo")
                .contains("static class Nested {\n        static String keep()");

        // Non-deletion visibility narrowing must never strip blank lines after `{` or before `}`.
        var narrowedAfter = Files.readString(narrowedFile);
        assertThat(narrowedAfter)
                .contains("class NarrowMe {\n\n    static String ping()")
                .contains("    }\n\n}");
    }

    @Test
    void resolvesGitExecutableFromEnvAndCaseInsensitiveWindowsPath(@TempDir Path dir) throws IOException {
        var gitBinDir = dir.resolve("Git Cmd");
        Files.createDirectories(gitBinDir);
        var fakeGitExe = gitBinDir.resolve("git.exe");
        Files.writeString(fakeGitExe, "");

        assertThat(Fix.resolveGitExecutable(
                java.util.Map.of("JAKIRI_GIT", "/custom/git"), "Linux"))
                .isEqualTo("/custom/git");
        assertThat(Fix.resolveGitExecutable(
                java.util.Map.of("Path", "\"" + gitBinDir + "\";C:\\Windows\\System32"), "Windows 10"))
                .isEqualTo(fakeGitExe.toString());
        assertThat(Fix.resolveGitExecutable(java.util.Map.of(), "Mac OS X"))
                .isEqualTo("git");
    }

    @Test
    void peelsBreakingSuspectsAndCommitsSessionCheckpoint(@TempDir Path dir) throws IOException {
        var src = dir.resolve("src/main/java/demo");
        var extra = dir.resolve("src/main/java/demo/extra");
        Files.createDirectories(src);
        Files.createDirectories(extra);

        // 3 dead classes imported by live App (deleting them breaks App's unused single-type imports)
        for (var i = 1; i <= 3; i++) {
            Files.writeString(extra.resolve("ImportedDead" + i + ".java"), """
                    package demo.extra;
                    public final class ImportedDead%d {}
                    """.formatted(i));
        }
        // 24 clean dead classes that can be deleted safely
        for (var i = 1; i <= 24; i++) {
            Files.writeString(src.resolve("CleanDead" + i + ".java"), """
                    package demo;
                    final class CleanDead%d {
                        static int val() { return %d; }
                    }
                    """.formatted(i, i));
        }
        Files.writeString(src.resolve("App.java"), """
                package demo;
                import demo.extra.ImportedDead1;
                import demo.extra.ImportedDead2;
                import demo.extra.ImportedDead3;
                public final class App {
                    public static void main(String[] args) {
                        System.out.println("ok");
                    }
                }
                """);

        var model = singleUnitModel(dir);
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, true);
        assertThat(summary.fixedFindings()).isEqualTo(24);
        assertThat(summary.broken()).hasSize(3);
        for (var i = 1; i <= 24; i++) {
            assertThat(src.resolve("CleanDead" + i + ".java")).doesNotExist();
        }
        for (var i = 1; i <= 3; i++) {
            assertThat(extra.resolve("ImportedDead" + i + ".java")).exists();
        }
    }

    private static void runGit(Path dir, String... args) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(dir.toString());
        cmd.addAll(List.of(args));
        var proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        var out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(proc.waitFor()).as("git %s: %s", List.of(args), out).isZero();
    }
}
