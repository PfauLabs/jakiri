package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class InjectedMethodsRuleTest {

    @Test
    void flagsIssue69BoundMethodRefsEvenWhenTestsPassCustomLambdas(@TempDir Path dir) throws Exception {
        var report = TestModels.analyzeFixture(dir, "injected-methods/issue69", "injected-methods");

        assertThat(report.findings()).hasSize(1);
        var f = report.findings().getFirst();
        assertThat(f.rule().name()).isEqualTo("injected-methods");
        assertThat(f.message()).contains("Shipper", "demo.Main.CoreLink", "`ready`", "`send`");
        assertThat(f.message()).doesNotContain("now");
        assertThat(f.fix()).contains("inject `CoreLink` directly into `Shipper`");
        assertThat(f.evidence()).anyMatch(e -> e.contains("bound methods: `ready`, `send`"));
    }

    @Test
    void flagsForwardingLambdasAndFieldReceiversAcrossMultipleProductionSites(@TempDir Path dir) throws Exception {
        var report = TestModels.analyzeFixture(dir, "injected-methods/ForwardingLambdas.java", "injected-methods");

        assertThat(report.findings()).hasSize(1);
        var f = report.findings().getFirst();
        assertThat(f.message()).contains("Worker", "demo.ForwardingLambdas.Db", "`connected`", "`write`");
        assertThat(f.evidence()).anyMatch(e -> e.contains("2 production call sites"));
    }

    @Test
    void crossModuleCollaboratorSuggestsExtractingNarrowInterface(@TempDir Path dir) throws Exception {
        var domainSrc =
                TestModels.copyFixture("injected-methods/cross-module/domain", dir.resolve("domain/src/main/java"));
        var infraSrc =
                TestModels.copyFixture("injected-methods/cross-module/infra", dir.resolve("infra/src/main/java"));
        var domainUnit = TestModels.unitBuilder(":domain", "main")
                .javaDirs(List.of(domainSrc))
                .build();
        var infraUnit = TestModels.unitBuilder(":infra", "main")
                .javaDirs(List.of(infraSrc))
                .dependencies(List.of(":domain/main"))
                .build();
        var model = new BuildModel(
                dir, List.of(domainUnit, infraUnit), Set.of(), List.of("demo.infra.InfraApp"), List.of());

        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("injected-methods"), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings()).hasSize(1);
        assertThat(report.findings().getFirst().fix()).contains("extract a narrow interface in `:domain`", "HttpLink");
    }

    @Test
    void staysSilentOnSingleCallbackDifferentReceiversVaryingStrategiesCurriedLambdasRecordsAndTestOnly(
            @TempDir Path dir) throws Exception {
        var report = TestModels.analyzeFixture(dir, "injected-methods/clean-cases", "injected-methods");

        assertThat(report.findings()).isEmpty();
    }

    @Test
    void staysSilentOnPublicConstructorOfPublishedModule(@TempDir Path dir) throws Exception {
        var fixture = "injected-methods/PublicWiring.java";

        assertThat(TestModels.analyzeFixture(dir.resolve("app"), fixture, false, "injected-methods")
                        .findings())
                .hasSize(2);
        var published = TestModels.analyzeFixture(dir.resolve("library"), fixture, true, "injected-methods");
        assertThat(published.findings()).hasSize(1);
        assertThat(published.findings().getFirst().message()).contains("Internal");
    }

    @Test
    void staysSilentWhenBoundMethodsArePrivateAndStillFlagsNonPrivateMethods(@TempDir Path dir) throws Exception {
        var report = TestModels.analyzeFixture(dir, "injected-methods/private-methods", "injected-methods");

        assertThat(report.findings()).hasSize(1);
        var f = report.findings().getFirst();
        assertThat(f.message()).contains("FlaggedHelper", "demo.PrivateMethods", "`ready`", "`send`");
        assertThat(f.evidence()).anySatisfy(e -> assertThat(e).contains("isPackageReady", "sendPackage"));
    }
}
