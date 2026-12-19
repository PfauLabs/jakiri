package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static io.pfaulabs.jakiri.TestModels.singleUnitModel;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FixTest {

    @Test
    void fixesUnwiredWriteOnlyNullableAndPreservesCrlfAndBom(@TempDir Path dir) throws IOException {
        var mainSrc = TestModels.copyFixture("fix/crlf-bom", dir.resolve("src/main/java"));
        var src = mainSrc.resolve("demo");
        var deadFile = src.resolve("DeadClass.java");

        var appFile = src.resolve("App.java");
        var crlfBom =
                "\uFEFF" + TestModels.readFixture("fix/crlf-bom/demo/App.java").replace("\n", "\r\n");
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
                .allSatisfy(f ->
                        assertThat(f.pos().file()).doesNotEndWith("App.java").doesNotEndWith("DeadClass.java"));
        assertThat(deadFile).doesNotExist();

        var after = Files.readString(appFile, StandardCharsets.UTF_8);
        assertThat(after)
                .startsWith("\uFEFF")
                .contains("\r\n")
                .doesNotContain("deadCounter", "@Nullable", "jakiri-ignore");
    }

    @Test
    void enforcesCleanGitTreeAndAllowsCommittedRepoWithoutAllowDirty(@TempDir Path dir) throws Exception {
        TestModels.copyFixture("fix/clean-git/App.java", dir.resolve("src/main/java"));
        var appFile = dir.resolve("src/main/java/demo/App.java");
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
        // DeadHelper is imported in App (so deleting DeadHelper breaks App's unused single-type import,
        // while deleting App's standalone dead method succeeds).
        var src = TestModels.copyFixture("fix/bisect", dir.resolve("src/main/java"))
                .resolve("demo");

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
        var helperFile = TestModels.copyFixture("fix/narrow-visibility", dir.resolve("src/main/java"))
                .resolve("demo/Helper.java");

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
        var src = TestModels.copyFixture("fix/blank-lines", dir.resolve("src/main/java"))
                .resolve("demo");
        var mapperFile = src.resolve("CandidateMapper.java");
        var narrowedFile = src.resolve("NarrowMe.java");

        var model = singleUnitModel(dir);
        var summary = Fix.run(
                dir, model, Configuration.EMPTY, Set.of("unwired-code", "overwide-visibility"), null, false, true);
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

        assertThat(GitWorktreeGuard.resolveGitExecutable(Map.of("JAKIRI_GIT", "/custom/git"), "Linux"))
                .isEqualTo("/custom/git");
        assertThat(GitWorktreeGuard.resolveGitExecutable(
                        Map.of("Path", "\"" + gitBinDir + "\";C:\\Windows\\System32"), "Windows 10"))
                .isEqualTo(fakeGitExe.toString());
        assertThat(GitWorktreeGuard.resolveGitExecutable(Map.of(), "Mac OS X")).isEqualTo("git");
    }

    @Test
    void peelsBreakingSuspectsAndCommitsSessionCheckpoint(@TempDir Path dir) throws IOException {
        var mainSrc = TestModels.copyFixture("fix/peel-checkpoint/src", dir.resolve("src/main/java"));
        var src = mainSrc.resolve("demo");
        var extra = src.resolve("extra");
        var cleanDeadTemplate = TestModels.readFixture("fix/peel-checkpoint/CleanDead.java.tmpl");

        // 24 clean dead classes that can be deleted safely
        for (var i = 1; i <= 24; i++) {
            Files.writeString(src.resolve("CleanDead" + i + ".java"), cleanDeadTemplate.formatted(i, i));
        }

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

    @Test
    void issue56_prunesNewlyUnusedImportsAndDeletesOrphanedTypes(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var mainSrc = TestModels.copyFixture("fix/issue56", dir.resolve("src/main/java"));
        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(mainSrc))
                .classpath(jars)
                .annotationProcessorPath(jars)
                .build();
        var model = new BuildModel(dir, List.of(unit), new TreeSet<>(), List.of("demo.Main"), List.of());

        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code"), null, false, true);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.fixedFindings()).isEqualTo(4);
        assertThat(mainSrc.resolve("demo/dto/Change.java")).doesNotExist();
        assertThat(mainSrc.resolve("demo/dto/Diff.java")).doesNotExist();
        assertThat(Files.readString(mainSrc.resolve("demo/strategy/Strategy.java")))
                .doesNotContain(
                        "import demo.dto.Change;", "import demo.dto.Diff;", "import java.util.HashSet;", "compute")
                .contains("import lombok.RequiredArgsConstructor;", "public String name()");
    }

    @Test
    void issue57_lombokRequiredArgsConstructorWriteOnlyFixKeepsAnnotation(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var mainSrc = TestModels.copyFixture("fix/issue57", dir.resolve("src/main/java"));
        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(mainSrc))
                .classpath(jars)
                .annotationProcessorPath(jars)
                .build();
        var model = new BuildModel(dir, List.of(unit), new TreeSet<>(), List.of("demo.Main"), List.of());

        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("write-only-state"), null, false, true);

        // DI-only @Service bean: deleting unusedRepo succeeds cleanly while keeping @RequiredArgsConstructor!
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(Files.readString(mainSrc.resolve("demo/DiService.java")))
                .contains("@RequiredArgsConstructor", "private final Repo repo;")
                .doesNotContain("unusedRepo");

        // Caller-constructed Planner: rolls back with the REAL Lombok-generated constructor mismatch error!
        assertThat(summary.broken()).hasSize(1);
        assertThat(summary.broken().get(0).error())
                .contains("constructor Planner in class demo.Planner cannot be applied to given types")
                .contains("required: demo.Repo")
                .doesNotContain("required: no arguments")
                .doesNotContain("not initialized in the default constructor");
        assertThat(Files.readString(mainSrc.resolve("demo/Planner.java")))
                .contains("@RequiredArgsConstructor", "private final UnusedRepo unusedRepo;");
    }

    @Test
    void peelingConstructorMismatchAcrossMainAndTestAvoidsBisectionAndReextract(@TempDir Path dir) throws Exception {
        var model = buildLombokVaultModel(dir, 8, false, false);

        var summary =
                Fix.run(dir, model, Configuration.EMPTY, Set.of("unwired-code", "write-only-state"), null, false, true);

        // All 8 deadHelper methods fixed; only VaultService.unusedDep rolled back.
        assertThat(summary.fixedFindings()).isEqualTo(8);
        assertThat(summary.broken()).hasSize(1);
        assertThat(summary.broken().getFirst().error())
                .contains("constructor VaultService in class demo.VaultService cannot be applied to given types");

        // Surgical peeling: 1 initial failed compile + 1 clean compile after peeling VaultService.unusedDep.
        // Zero bisection splits, zero retries, and zero reextract compiles (reuses checkpoint facts).
        var timings = summary.timings();
        assertThat(timings.compileStats().diagnoseCompiles()).isEqualTo(2);
        assertThat(timings.verifyStats().peelRounds()).isEqualTo(1);
        assertThat(timings.verifyStats().bisectSplits()).isZero();
        assertThat(timings.verifyStats().retriedCandidates()).isZero();
        assertThat(timings.compileStats().reextractCompiles()).isZero();
    }

    @Test
    void constructorMismatchPeelsOnlyConstructorEditWhenSameClassHasVisibilityAndDeadCodeEdits(@TempDir Path dir)
            throws Exception {
        var model = buildLombokVaultModel(dir, 12, true, true);

        var summary = Fix.run(
                dir,
                model,
                Configuration.EMPTY,
                Set.of("unwired-code", "write-only-state", "overwide-visibility"),
                null,
                false,
                true);

        // Only VaultService.unusedDep should be rejected; deadVaultHelper + visibility edits in VaultService stay
        // fixed.
        assertThat(summary.broken()).hasSize(1);
        assertThat(summary.broken().getFirst().label()).contains("unusedDep");
        var vaultText = Files.readString(dir.resolve("src/main/java/demo/VaultService.java"));
        assertThat(vaultText).contains("unusedDep");
        assertThat(vaultText).doesNotContain("deadVaultHelper");
        assertThat(vaultText).doesNotContain("public class VaultService");

        // Zero bisection splits, zero wasted retries, zero reextract compiles, and partial verify on Round 2!
        var timings = summary.timings();
        var compile = timings.compileStats();
        assertThat(compile.diagnoseCompiles()).isEqualTo(2);
        assertThat(compile.reextractCompiles()).isZero();
        assertThat(compile.partialUnits()).isGreaterThanOrEqualTo(1);
        assertThat(compile.compiledFiles()).isLessThan(compile.totalFiles());
        assertThat(timings.verifyStats().peelRounds()).isEqualTo(1);
        assertThat(timings.verifyStats().bisectSplits()).isZero();
        assertThat(timings.verifyStats().retriedCandidates()).isZero();
    }

    private static BuildModel buildLombokVaultModel(
            Path dir, int depCount, boolean withCleanModules, boolean withDeadVaultHelper) throws Exception {
        var lombokJar = lombokJar();
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        var mainFiles = new TreeMap<String, String>();
        var testFiles = new TreeMap<String, String>();
        var depServiceTemplate = TestModels.readFixture("fix/lombok-vault/DepService.java.tmpl");
        var cleanModuleTemplate = TestModels.readFixture("fix/lombok-vault/CleanModule.java.tmpl");
        var cleanModuleTestTemplate = TestModels.readFixture("fix/lombok-vault/CleanModuleTest.java.tmpl");
        var vaultServiceTemplate = TestModels.readFixture("fix/lombok-vault/VaultService.java.tmpl");
        var appTemplate = TestModels.readFixture("fix/lombok-vault/App.java.tmpl");
        var vaultServiceTestTemplate = TestModels.readFixture("fix/lombok-vault/VaultServiceTest.java.tmpl");
        var params = new StringBuilder();
        var fields = new StringBuilder();
        var args = new StringBuilder();
        for (var i = 1; i <= depCount; i++) {
            var cls = "DepService" + i;
            mainFiles.put("demo/" + cls + ".java", depServiceTemplate.formatted(cls, cls, i));
            fields.append("    private final ")
                    .append(cls)
                    .append(" dep")
                    .append(i)
                    .append(";\n");
            if (i > 1) args.append(", ");
            args.append("new ").append(cls).append("()");
            params.append(" + dep").append(i).append(".ping()");
        }
        var keepRefs = new StringBuilder();
        if (withCleanModules) {
            for (var i = 1; i <= depCount; i++) {
                var cls = "CleanModule" + i;
                mainFiles.put("demo/" + cls + ".java", cleanModuleTemplate.formatted(cls, cls));
                testFiles.put("demo/" + cls + "Test.java", cleanModuleTestTemplate.formatted(cls, cls));
                keepRefs.append(cls).append(".class.getName(), ");
            }
        }
        TestModels.copyFixture("fix/lombok-vault/UnusedDep.java", mainSrc);
        var extraMethod = withDeadVaultHelper ? "\n\n    public void deadVaultHelper() {}\n" : "";
        mainFiles.put("demo/VaultService.java", vaultServiceTemplate.formatted(fields, params, extraMethod));
        mainFiles.put("demo/App.java", appTemplate.formatted(keepRefs));
        testFiles.put("demo/VaultServiceTest.java", vaultServiceTestTemplate.formatted(args));
        TestModels.writeSources(mainSrc, mainFiles);
        TestModels.writeSources(testSrc, testFiles);

        var mainUnit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(mainSrc))
                .classpath(List.of(lombokJar))
                .annotationProcessorPath(List.of(lombokJar))
                .build();
        var testUnit = TestModels.unitBuilder(":", "test")
                .isTest(true)
                .javaDirs(List.of(testSrc))
                .classpath(List.of(lombokJar))
                .annotationProcessorPath(List.of(lombokJar))
                .dependencies(List.of(":/main"))
                .build();
        return new BuildModel(dir, List.of(mainUnit, testUnit), new TreeSet<>(), List.of("demo.App"), List.of());
    }

    private static void runGit(Path dir, String... args) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(dir.toString());
        cmd.addAll(List.of(args));
        var proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        var out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(proc.waitFor()).as("git %s: %s", List.of(args), out).isZero();
    }
}
