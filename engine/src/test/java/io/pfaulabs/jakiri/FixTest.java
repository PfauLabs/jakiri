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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
        var crlfBom = "\uFEFF" + """
                package demo;
                public class App {
                    private int deadCounter = 0;
                    // jakiri-ignore[unwired-code]: stale comment
                    public static void main(String[] args) {
                        new App().run("hi");
                    }
                    void run(@Nullable String msg) {
                        deadCounter = 1;
                        System.out.println(msg);
                    }
                }
                """.replace("\n", "\r\n");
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

        assertThat(GitWorktreeGuard.resolveGitExecutable(java.util.Map.of("JAKIRI_GIT", "/custom/git"), "Linux"))
                .isEqualTo("/custom/git");
        assertThat(GitWorktreeGuard.resolveGitExecutable(
                        java.util.Map.of("Path", "\"" + gitBinDir + "\";C:\\Windows\\System32"), "Windows 10"))
                .isEqualTo(fakeGitExe.toString());
        assertThat(GitWorktreeGuard.resolveGitExecutable(java.util.Map.of(), "Mac OS X"))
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

    @Test
    void issue56_prunesNewlyUnusedImportsAndDeletesOrphanedTypes(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var mainSrc = dir.resolve("src/main/java");
        TestModels.writeSources(
                mainSrc,
                Map.of(
                        "demo/dto/Change.java", """
                        package demo.dto;
                        public record Change(String roleId) {}
                        """,
                        "demo/dto/Diff.java", """
                        package demo.dto;
                        import java.util.Set;
                        public record Diff(Set<String> grant) {}
                        """,
                        "demo/strategy/Resolver.java", """
                        package demo.strategy;
                        import java.util.Set;
                        public class Resolver {
                            public Set<String> resolve(String id) {
                                return Set.of(id);
                            }
                        }
                        """,
                        "demo/strategy/Strategy.java", """
                        package demo.strategy;

                        import demo.dto.Change;
                        import demo.dto.Diff;
                        import java.util.HashSet;
                        import lombok.RequiredArgsConstructor;

                        @RequiredArgsConstructor
                        public class Strategy {
                            private final Resolver resolver;

                            public String name() {
                                return "strategy:" + resolver.getClass().getSimpleName();
                            }

                            public Diff compute(Change change) {
                                return new Diff(new HashSet<>(resolver.resolve(change.roleId())));
                            }
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        import demo.strategy.Resolver;
                        import demo.strategy.Strategy;
                        public class Main {
                            public static void main(String[] args) {
                                System.out.println(new Strategy(new Resolver()).name());
                            }
                        }
                        """));
        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                jars,
                jars,
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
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
        var mainSrc = dir.resolve("src/main/java");
        TestModels.writeSources(
                mainSrc,
                Map.of(
                        "org/springframework/stereotype/Service.java", """
                        package org.springframework.stereotype;
                        import java.lang.annotation.*;
                        @Retention(RetentionPolicy.RUNTIME)
                        @Target(ElementType.TYPE)
                        public @interface Service {}
                        """,
                        "demo/Repo.java", """
                        package demo;
                        public class Repo {
                            public String fetch() { return "ok"; }
                        }
                        """,
                        "demo/UnusedRepo.java", """
                        package demo;
                        public class UnusedRepo {}
                        """,
                        "demo/DiService.java", """
                        package demo;
                        import lombok.RequiredArgsConstructor;
                        import org.springframework.stereotype.Service;

                        @Service
                        @RequiredArgsConstructor
                        public class DiService {
                            private final Repo repo;
                            private final UnusedRepo unusedRepo;

                            public String run() {
                                return repo.fetch();
                            }
                        }
                        """,
                        "demo/Planner.java", """
                        package demo;
                        import lombok.RequiredArgsConstructor;

                        @RequiredArgsConstructor
                        public class Planner {
                            private final Repo repo;
                            private final UnusedRepo unusedRepo;

                            public String run() {
                                return repo.fetch();
                            }
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) {
                                System.out.println(new Planner(new Repo(), new UnusedRepo()).run());
                            }
                        }
                        """));
        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                jars,
                jars,
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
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
        var lombokJar = lombokJar();
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        var mainFiles = new java.util.LinkedHashMap<String, String>();
        // Create 8 unrelated service classes that ALSO appear as Planner constructor parameter types
        // (so wideTokens on the javac diagnostic would falsely match all of them if strict peeling failed).
        var params = new StringBuilder();
        var fields = new StringBuilder();
        var args = new StringBuilder();
        for (var i = 1; i <= 8; i++) {
            var cls = "DepService" + i;
            mainFiles.put("demo/" + cls + ".java", """
                    package demo;
                    public class %s {
                        public String ping() { return "%s"; }
                        public void deadHelper%d() {}
                    }
                    """.formatted(cls, cls, i));
            fields.append("    private final ")
                    .append(cls)
                    .append(" dep")
                    .append(i)
                    .append(";\n");
            if (i > 1) {
                args.append(", ");
            }
            args.append("new ").append(cls).append("()");
            params.append(" + dep").append(i).append(".ping()");
        }
        mainFiles.put("demo/UnusedDep.java", """
                package demo;
                public class UnusedDep {}
                """);
        mainFiles.put("demo/VaultService.java", """
                package demo;
                import lombok.RequiredArgsConstructor;

                @RequiredArgsConstructor
                public class VaultService {
                %s    private final UnusedDep unusedDep;

                    public String run() {
                        return ""%s;
                    }
                }
                """.formatted(fields, params));
        mainFiles.put("demo/App.java", """
                package demo;
                public class App {
                    public static void main(String[] args) {
                        System.out.println(VaultService.class.getName());
                    }
                }
                """);
        TestModels.writeSources(mainSrc, mainFiles);
        TestModels.writeSources(testSrc, Map.of("demo/VaultServiceTest.java", """
                        package demo;
                        public class VaultServiceTest {
                            public void exercise() {
                                var svc = new VaultService(%s, new UnusedDep());
                                System.out.println(svc.run());
                            }
                        }
                        """.formatted(args)));

        var mainUnit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(lombokJar),
                List.of(lombokJar),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var testUnit = new BuildModel.UnitModel(
                ":/test",
                ":",
                "test",
                true,
                false,
                List.of(testSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(lombokJar),
                List.of(lombokJar),
                List.of(":/main"),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(dir, List.of(mainUnit, testUnit), new TreeSet<>(), List.of("demo.App"), List.of());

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
        assertThat(timings.verifyCompiles()).isEqualTo(2);
        assertThat(timings.verifyStats().peelRounds()).isEqualTo(1);
        assertThat(timings.verifyStats().bisectSplits()).isZero();
        assertThat(timings.verifyStats().retriedCandidates()).isZero();
        assertThat(timings.reextractCompiles()).isZero();
    }

    @Test
    void constructorMismatchPeelsOnlyConstructorEditWhenSameClassHasVisibilityAndDeadCodeEdits(@TempDir Path dir)
            throws Exception {
        var lombokJar = lombokJar();

        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        var mainFiles = new java.util.TreeMap<String, String>();
        var testFiles = new java.util.TreeMap<String, String>();
        var params = new StringBuilder();
        var fields = new StringBuilder();
        var args = new StringBuilder();
        for (var i = 1; i <= 12; i++) {
            var cls = "DepService" + i;
            mainFiles.put("demo/" + cls + ".java", """
                    package demo;
                    public class %s {
                        public String ping() { return "%s"; }
                        public void deadHelper%d() {}
                    }
                    """.formatted(cls, cls, i));
            fields.append("    private final ")
                    .append(cls)
                    .append(" dep")
                    .append(i)
                    .append(";\n");
            if (i > 1) args.append(", ");
            args.append("new ").append(cls).append("()");
            params.append(" + dep").append(i).append(".ping()");
        }
        // Unrelated clean files + tests so file-level incremental verification also activates
        for (var i = 1; i <= 12; i++) {
            var cls = "CleanModule" + i;
            mainFiles.put("demo/" + cls + ".java", """
                    package demo;
                    class %s {
                        String value() { return "%s"; }
                    }
                    """.formatted(cls, cls));
            testFiles.put("demo/" + cls + "Test.java", """
                    package demo;
                    class %sTest {
                        void verify() { System.out.println(new %s().value()); }
                    }
                    """.formatted(cls, cls));
        }
        mainFiles.put("demo/UnusedDep.java", "package demo;\npublic class UnusedDep {}\n");
        // VaultService has BOTH overwide-visibility (class + run()) AND unwired-code (deadVaultHelper)
        // AND the write-only-state field (unusedDep) that breaks the Lombok constructor call in tests.
        mainFiles.put("demo/VaultService.java", """
                package demo;
                import lombok.RequiredArgsConstructor;

                @RequiredArgsConstructor
                public class VaultService {
                %s    private final UnusedDep unusedDep;

                    public String run() {
                        return ""%s;
                    }

                    public void deadVaultHelper() {}
                }
                """.formatted(fields, params));
        mainFiles.put("demo/App.java", """
                package demo;
                public class App {
                    public static void main(String[] args) {
                        var keep = new String[] {
                            CleanModule1.class.getName(), CleanModule2.class.getName(),
                            CleanModule3.class.getName(), CleanModule4.class.getName(),
                            CleanModule5.class.getName(), CleanModule6.class.getName(),
                            CleanModule7.class.getName(), CleanModule8.class.getName(),
                            CleanModule9.class.getName(), CleanModule10.class.getName(),
                            CleanModule11.class.getName(), CleanModule12.class.getName(),
                            VaultService.class.getName()
                        };
                        System.out.println(keep.length);
                    }
                }
                """);
        testFiles.put("demo/VaultServiceTest.java", """
                package demo;
                class VaultServiceTest {
                    void exercise() {
                        var svc = new VaultService(%s, new UnusedDep());
                        System.out.println(svc.run());
                    }
                }
                """.formatted(args));
        TestModels.writeSources(mainSrc, mainFiles);
        TestModels.writeSources(testSrc, testFiles);

        var mainUnit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(lombokJar),
                List.of(lombokJar),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var testUnit = new BuildModel.UnitModel(
                ":/test",
                ":",
                "test",
                true,
                false,
                List.of(testSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(lombokJar),
                List.of(lombokJar),
                List.of(":/main"),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(dir, List.of(mainUnit, testUnit), new TreeSet<>(), List.of("demo.App"), List.of());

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
        var vaultText = Files.readString(mainSrc.resolve("demo/VaultService.java"));
        assertThat(vaultText).contains("unusedDep");
        assertThat(vaultText).doesNotContain("deadVaultHelper");
        assertThat(vaultText).doesNotContain("public class VaultService");

        // Zero bisection splits and zero wasted retries despite multiple edits in VaultService.java!
        var timings = summary.timings();
        assertThat(timings.verifyCompiles()).isEqualTo(2);
        assertThat(timings.verifyStats().peelRounds()).isEqualTo(1);
        assertThat(timings.verifyStats().bisectSplits()).isZero();
        assertThat(timings.verifyStats().retriedCandidates()).isZero();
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
