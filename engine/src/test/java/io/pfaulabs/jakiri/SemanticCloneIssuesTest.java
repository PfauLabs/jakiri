package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.analyzeLombokFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static io.pfaulabs.jakiri.TestModels.unit;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SemanticCloneIssuesTest {

    private static Finding.Report analyzeUnits(Path root, List<BuildModel.UnitModel> units) {
        var model = new BuildModel(root, units, Set.of(), List.of(), List.of());
        return Analyzer.analyze(
                        model, Configuration.EMPTY, new TreeSet<>(Set.of("semantic-clone")), null, Map.of(), Set.of())
                .report();
    }

    // Issue #27a: Lombok @NonNull injects null-check statements that must not inflate statement counts
    @Test
    void issue27_lombokNonNullChecksDoNotInflateOneStatementOverrides(@TempDir Path dir) throws IOException {
        var report = analyzeLombokFixture(dir, "semantic-clone/issue27-lombok-nonnull", "semantic-clone");

        // setTheme/setLanguage (1 user stmt + 2 Lombok @NonNull checks) must NOT be flagged,
        // while fmtA/fmtB (3 user stmts + 2 Lombok @NonNull checks) IS flagged with 3 statements (not 5).
        assertThat(report.findings()).hasSize(1).first().satisfies(f -> {
            assertThat(f.key()).contains("fmtB");
            assertThat(f.evidence().get(0)).contains("(3 statements)");
        });
    }

    // Issue #27b: Never suggest removing an @Override that implements a distinct interface contract
    @Test
    void issue27_distinctInterfaceOverridesSuggestSharedHelperInsteadOfRemoval(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "semantic-clone/issue27-distinct-interface-overrides", "semantic-clone");

        assertThat(report.findings()).hasSize(1).first().satisfies(f -> {
            assertThat(f.fix()).contains("extract shared logic");
            assertThat(f.fix()).doesNotContain("and remove");
        });
    }

    // Issue #33 (Case 1): Sibling overrides of the same inherited method (abstract and concrete) must be skipped
    @Test
    void issue33_skipsSiblingOverridesOfSameInheritedMethod(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "semantic-clone/issue33-sibling-overrides", "semantic-clone");

        assertThat(report.findings()).isEmpty();
    }

    // Issue #33 (Case 2): Grandchild restoring grandparent behavior over an intermediate override must be skipped
    @Test
    void issue33_skipsGrandchildRestoringGrandparentBehavior(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "semantic-clone/issue33-grandchild-restores-grandparent", "semantic-clone");

        assertThat(report.findings()).isEmpty();
    }

    // Issue #34: Generic type arguments must not be erased during canonicalization,
    // while alpha-renamed method type parameters still match.
    @Test
    void issue34_preservesGenericTypeArgumentsWhileAlphaNormalizingMethodTypeParams(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "semantic-clone/Stats.java", "semantic-clone");

        assertThat(report.findings()).hasSize(1).first().satisfies(f -> {
            assertThat(f.key()).contains("firstSortedB");
            assertThat(f.message()).contains("firstSortedA");
        });
    }

    private static Path compileJar(Path workDir, Path jarPath, String fixturePath) throws IOException {
        var srcDir = copyFixture(fixturePath, workDir.resolve("src"));
        var outDir = workDir.resolve("classes");
        Files.createDirectories(outDir);
        var compiler = ToolProvider.getSystemJavaCompiler();
        var javaFiles = new ArrayList<String>();
        try (var walk = Files.walk(srcDir)) {
            walk.filter(p -> p.toString().endsWith(".java")).sorted().forEach(p -> javaFiles.add(p.toString()));
        }
        var args = new ArrayList<String>(List.of("--release", "21", "-d", outDir.toString()));
        args.addAll(javaFiles);
        var rc = compiler.run(null, null, null, args.toArray(String[]::new));
        assertThat(rc).as("compile test jar %s", jarPath.getFileName()).isZero();

        Files.createDirectories(jarPath.getParent());
        try (var jos = new JarOutputStream(Files.newOutputStream(jarPath));
                var walk = Files.walk(outDir)) {
            var classFiles = walk.filter(Files::isRegularFile).sorted().toList();
            for (var cf : classFiles) {
                var entryName = outDir.relativize(cf).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(entryName));
                jos.write(Files.readAllBytes(cf));
                jos.closeEntry();
            }
        }
        return jarPath;
    }

    private static BuildModel.UnitModel unitWithClasspath(
            String unitId,
            String projectPath,
            Path srcDir,
            List<Path> classpath,
            List<String> deps,
            List<String> externalArtifacts) {
        return TestModels.unitBuilder(projectPath, "main")
                .unitId(unitId)
                .javaDirs(List.of(srcDir))
                .classpath(classpath)
                .dependencies(deps)
                .externalArtifacts(externalArtifacts)
                .build();
    }

    // Issue #35 & #44: Version-shim conflict is decided per clone pair from resolved external types:
    // - clones calling an external type from conflicting JARs (commons-lang3 3.12 vs 3.17) are skipped;
    // - clones in the SAME modules using only shared project modules (:core), JDK, or a shared-version JAR (slf4j) ARE
    // reported.
    @Test
    void issue35_and_44_decidesExternalArtifactConflictPerClonePair(@TempDir Path dir) throws IOException {
        var lang3Old = compileJar(
                dir.resolve("jars/lang3-old"),
                dir.resolve("libs/commons-lang3-3.12.0.jar"),
                "semantic-clone/issue35-external-conflict/lang3");
        var lang3New = compileJar(
                dir.resolve("jars/lang3-new"),
                dir.resolve("libs/commons-lang3-3.17.0.jar"),
                "semantic-clone/issue35-external-conflict/lang3");
        var slf4jShared = compileJar(
                dir.resolve("jars/slf4j"),
                dir.resolve("libs/slf4j-api-2.0.16.jar"),
                "semantic-clone/issue35-external-conflict/slf4j");

        var coreSrc = copyFixture("semantic-clone/issue35-external-conflict/core", dir.resolve("core/src/main/java"));
        var oldSrc =
                copyFixture("semantic-clone/issue35-external-conflict/shim-old", dir.resolve("shim-old/src/main/java"));
        var newSrc =
                copyFixture("semantic-clone/issue35-external-conflict/shim-new", dir.resolve("shim-new/src/main/java"));

        var core = unit(":core/main", ":core", "main", false, coreSrc, List.of());
        var shimOld = unitWithClasspath(
                ":shim-old/main",
                ":shim-old",
                oldSrc,
                List.of(lang3Old, slf4jShared),
                List.of(":core/main"),
                List.of("org.apache.commons:commons-lang3:3.12.0", "org.slf4j:slf4j-api:2.0.16"));
        var shimNew = unitWithClasspath(
                ":shim-new/main",
                ":shim-new",
                newSrc,
                List.of(lang3New, slf4jShared),
                List.of(":core/main"),
                List.of("org.apache.commons:commons-lang3:3.17.0", "org.slf4j:slf4j-api:2.0.16"));

        var report = analyzeUnits(dir, List.of(core, shimOld, shimNew));
        // labelWithCommons uses StringUtils from different JARs (3.12.0 vs 3.17.0) -> skipped!
        // writable (:core + JDK), shortenJdk (JDK), and logSharedDep (same slf4j JAR) -> all reported!
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.shim.old.LabelerImpl#writable(demo.core.Envelope,demo.core.Payload)",
                        "demo.shim.old.LabelerImpl#shortenJdk(java.lang.String,int)",
                        "demo.shim.old.LabelerImpl#logSharedDep(org.slf4j.Logger,java.lang.String)");
        assertThat(report.findings())
                .allSatisfy(f ->
                        assertThat(f.fix()).contains("extract shared logic").contains("shared module"));

        // Control: when both shims compile against the SAME commons-lang3 JAR, labelWithCommons IS also reported
        var shimOldSame = unitWithClasspath(
                ":shim-old/main",
                ":shim-old",
                oldSrc,
                List.of(lang3New, slf4jShared),
                List.of(":core/main"),
                List.of("org.apache.commons:commons-lang3:3.17.0", "org.slf4j:slf4j-api:2.0.16"));
        var controlReport = analyzeUnits(dir, List.of(core, shimOldSame, shimNew));
        assertThat(controlReport.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.shim.old.LabelerImpl#labelWithCommons(demo.core.Envelope,int)",
                        "demo.shim.old.LabelerImpl#writable(demo.core.Envelope,demo.core.Payload)",
                        "demo.shim.old.LabelerImpl#shortenJdk(java.lang.String,int)",
                        "demo.shim.old.LabelerImpl#logSharedDep(org.slf4j.Logger,java.lang.String)");
    }

    // Issue #35 (Case 2): Independent modules & private cross-class partners must suggest extracting shared logic,
    // while reachable public static upstream methods still suggest calling them directly.
    @Test
    void issue35_respectsModuleReachabilityAndMemberVisibilityInFixMessage(@TempDir Path dir) throws IOException {
        var clientSrc =
                copyFixture("semantic-clone/issue35-module-reachability/client", dir.resolve("client/src/main/java"));
        var serverSrc =
                copyFixture("semantic-clone/issue35-module-reachability/server", dir.resolve("server/src/main/java"));
        var coreSrc = copyFixture("semantic-clone/issue35-module-reachability/core", dir.resolve("core/src/main/java"));
        var appSrc = copyFixture("semantic-clone/issue35-module-reachability/app", dir.resolve("app/src/main/java"));

        var client = unit(":client/main", ":client", "main", false, clientSrc, List.of());
        var server = unit(":server/main", ":server", "main", false, serverSrc, List.of());
        var core = unit(":core/main", ":core", "main", false, coreSrc, List.of());
        var app = unit(":app/main", ":app", "main", false, appSrc, List.of(":core/main"));

        var report = analyzeUnits(dir, List.of(client, server, core, app));
        assertThat(report.findings()).hasSize(3);

        // 1. Independent modules (:client and :server) -> extract into shared module
        var independent = report.findings().stream()
                .filter(f -> f.key().contains("Fights#key"))
                .findFirst()
                .orElseThrow();
        assertThat(independent.fix())
                .contains("extract shared logic")
                .contains("shared module")
                .doesNotContain("and remove");

        // 2. Private partner in another class -> extract into shared helper (never call private method directly)
        var priv = report.findings().stream()
                .filter(f -> f.key().contains("PrivateB#mixPair"))
                .findFirst()
                .orElseThrow();
        assertThat(priv.fix()).contains("extract shared logic").doesNotContain("and remove");

        // 3. :app depends on :core and Prices.fmt is public static -> direct call + remove is valid
        var dep = report.findings().stream()
                .filter(f -> f.key().contains("AppPrices#fmtLocal"))
                .findFirst()
                .orElseThrow();
        assertThat(dep.fix()).isEqualTo("call `demo.core.Prices.fmt` instead and remove `fmtLocal`");
    }
}
