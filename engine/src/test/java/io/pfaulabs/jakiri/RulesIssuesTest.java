package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static io.pfaulabs.jakiri.TestModels.singleProjectFixtureModel;
import static io.pfaulabs.jakiri.TestModels.unit;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression tests for GitHub issues #28, #36, #37, and #38.
 */
final class RulesIssuesTest {

    // -------------------------------------------------------------------------
    // Issue #28: pass-through flags an interface default method overridden by a subtype
    // -------------------------------------------------------------------------

    @Test
    void passThroughSkipsOverriddenInterfaceDefaultMethod(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "rules-issues/issue28-pass-through-default", "pass-through");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.contains("Loadable#start"))
                .noneMatch(k -> k.contains("Stoppable#stop"))
                .anyMatch(k -> k.contains("Plain#run"));
    }

    // -------------------------------------------------------------------------
    // Issue #36: overwide-visibility narrows to private when tests override in anonymous subclass
    // -------------------------------------------------------------------------

    @Test
    void overwideVisibilityDoesNotNarrowToPrivateWhenTestOverridesInAnonymousSubclass(@TempDir Path dir)
            throws IOException {
        var model = singleProjectFixtureModel(
                dir, "rules-issues/issue36-same-pkg-test-override", false, List.of(), List.of(), 21);
        var greeterFile = dir.resolve("src/main/java/demo/Greeter.java");
        var rules = new TreeSet<>(Set.of("overwide-visibility"));
        var report = Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .filteredOn(f -> f.key().contains("Greeter#deliver"))
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.autofix()).isInstanceOf(Finding.NarrowVisibility.class);
                    var nv = (Finding.NarrowVisibility) f.autofix();
                    assertThat(nv.targetVisibility()).isEqualTo(Visibility.PACKAGE);
                });

        // Applying `jakiri fix` must compile BOTH main and test units without breaking compileTestJava.
        var summary = Fix.run(dir, model, Configuration.EMPTY, rules, null, false, true);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(summary.left().findings()).isEmpty();

        var after = Files.readString(greeterFile);
        assertThat(after).contains("void deliver(String text)").doesNotContain("private void deliver");
    }

    @Test
    void overwideVisibilityStaysSilentWhenCrossPackageTestOverridesInAnonymousSubclass(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "rules-issues/issue36-cross-pkg-test-override", "overwide-visibility");

        assertThat(report.findings()).noneMatch(f -> f.key().contains("Greeter#deliver"));
    }

    @Test
    void overwideVisibilityDoesNotNarrowToPrivateWhenSameFileAnonymousSubclassOverrides(@TempDir Path dir)
            throws IOException {
        var model = singleProjectFixtureModel(
                dir, "rules-issues/issue36-same-file-anon-override", false, List.of(), List.of(), 21);
        var greeterFile = dir.resolve("src/main/java/demo/Greeter.java");
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("overwide-visibility"), null, false, true);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(Files.readString(greeterFile))
                .contains("void deliver(String text)")
                .doesNotContain("private void deliver");
    }

    // -------------------------------------------------------------------------
    // Issue #37: single-impl-abstraction with anonymous impl in downstream module
    // -------------------------------------------------------------------------

    @Test
    void singleImplAbstractionSkipsDownstreamAnonymousImplAndNeverPrintsFileLocation(@TempDir Path dir)
            throws IOException {
        var coreSrc = copyFixture("rules-issues/issue37-downstream-anon-impl/core", dir.resolve("core/src/main/java"));
        var adapterSrc =
                copyFixture("rules-issues/issue37-downstream-anon-impl/adapter", dir.resolve("adapter/src/main/java"));
        var appSrc = copyFixture("rules-issues/issue37-downstream-anon-impl/app", dir.resolve("app/src/main/java"));

        var model = new BuildModel(
                dir,
                List.of(
                        unit(":core/main", ":core", "main", false, coreSrc, List.of()),
                        unit(":adapter/main", ":adapter", "main", false, adapterSrc, List.of(":core/main")),
                        unit(":app/main", ":app", "main", false, appSrc, List.of(":core/main", ":adapter/main"))),
                Set.of(),
                List.of(),
                List.of());

        var report = Analyzer.analyze(
                        model,
                        Configuration.EMPTY,
                        new TreeSet<>(Set.of("single-impl-abstraction")),
                        null,
                        Map.of(),
                        Set.of())
                .report();

        assertThat(report.findings()).isEmpty();
        assertThat(TextRenderer.render(report, dir, false, false))
                .doesNotContain("<anonymous>")
                .doesNotContain("java:");
    }

    // -------------------------------------------------------------------------
    // Issue #38: unwired-code with reflectively queried @Retention(RUNTIME) annotation
    // -------------------------------------------------------------------------

    @Test
    void unwiredCodeKeepsMethodsWithReflectivelyQueriedRuntimeAnnotationAlive(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "rules-issues/issue38-queried-runtime-annotation", "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.contains("Greeter#hello"))
                .noneMatch(k -> k.contains("Greeter#bye"))
                .noneMatch(k -> k.contains("Formatter"))
                .anyMatch(k -> k.contains("Greeter#deadHelper"))
                .anyMatch(k -> k.equals("demo.DeadGreeter"));
    }

    @Test
    void unwiredCodeStillFlagsDeadMethodsWithUnqueriedOrNonRuntimeProjectAnnotations(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "rules-issues/issue38-unqueried-or-non-runtime", "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .anyMatch(k -> k.contains("Greeter#unqueried"))
                .anyMatch(k -> k.contains("Greeter#classRetained"))
                .anyMatch(k -> k.contains("Greeter#deadQueried"));
    }

    @Test
    void unwiredCodeKeepsMetaAnnotatedAndClassQueriedRuntimeAnnotationsAlive(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "rules-issues/issue38-meta-and-class-queried", "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.equals("demo.MyPlugin"))
                .noneMatch(k -> k.contains("MyPlugin#<init>"))
                .noneMatch(k -> k.contains("MyPlugin#onStart"))
                .anyMatch(k -> k.contains("MyPlugin#neverCalled"));
    }
}
