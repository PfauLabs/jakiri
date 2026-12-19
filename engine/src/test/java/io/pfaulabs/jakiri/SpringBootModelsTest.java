package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for declarative Spring Boot & DI framework models:
 * DI-instantiated beans, proxy visibility safety, SpEL expression member references,
 * and blocking-in-async presets for Spring Data / JDBC / JPA / RestClient.
 */
final class SpringBootModelsTest {

    @Test
    void serviceComponentRepositoryCatchDeadPublicMethodsWhileKeepingPolymorphicAndFrameworkMembersLive(
            @TempDir Path dir) throws IOException {
        var report = analyzeSpringCase(dir, "di-beans", "unwired-code");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.FastStrategy#deadHelper()",
                        "demo.ComposedBean#deadOnComposed()",
                        "demo.ToolBean#deadOnComponent()");
    }

    @Test
    void proxyTypeAndMethodAnnotationsProtectPublicMethodsFromOverwideVisibility(@TempDir Path dir) throws IOException {
        var report = analyzeSpringCase(dir, "proxy-visibility", "overwide-visibility");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder("demo.PlainService#internalHelper()", "demo.PlainService#samePkgOnly()");
    }

    @Test
    void spelExprRefAttributesKeepBeanSelfAndTypeTargetsLiveWithoutFalseMatches(@TempDir Path dir) throws IOException {
        var report = analyzeSpringCase(dir, "spel-expr-refs", "unwired-code", "overwide-visibility");
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("unwired-code"))
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.GuardService#deadGuardMethod()",
                        "demo.FeatureFlags#deadFlag()",
                        "demo.PolicyChecker#deadPolicy()",
                        "demo.AuthUtil#deadCheck()",
                        "demo.ItemService#deadSecuredMethod()");
        // Dead @PreAuthorize method must not suggest adding @PreAuthorize to binding_annotations
        assertThat(report.findings())
                .filteredOn(f -> f.key().equals("demo.ItemService#deadSecuredMethod()"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf()).doesNotContain("PreAuthorize", "binding_annotations"));
        // SpEL-invoked methods are roots, so overwide-visibility stays silent on them
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("overwide-visibility"))
                .extracting(Finding.Item::key)
                .doesNotContain(
                        "demo.GuardService#canEdit(long)",
                        "demo.FeatureFlags#isBetaEnabled()",
                        "demo.PolicyChecker#allow(java.lang.String)",
                        "demo.AuthUtil#isAdmin()",
                        "demo.ItemService#isCacheable(long)",
                        "demo.ItemService#shouldSkip(java.lang.String)");
    }

    @Test
    void blockingInAsyncFlagsSpringDataJpaJdbcRestClientWhileKeepingReactiveClean(@TempDir Path dir)
            throws IOException {
        var report = TestModels.analyzeFixture(dir, "spring-boot/blocking-in-async", "blocking-in-async");
        assertThat(report.findings())
                .extracting(Finding.Item::message)
                .anyMatch(m -> m.contains("demo.UserJpaRepo.findByEmail"))
                .anyMatch(m -> m.contains("JdbcClient.MappedQuerySpec.list"))
                .anyMatch(m -> m.contains("jakarta.persistence.EntityManager.find"))
                .anyMatch(m -> m.contains("RestClient.RequestHeadersSpec.exchange"))
                .hasSize(4);
    }

    @Test
    void writeOnlyStateCatchesUnusedFieldOnServiceEvenWithJacksonAndAllowsMapCompute(@TempDir Path dir)
            throws IOException {
        var src = TestModels.copyFixtures(
                dir.resolve("src/main/java"), "spring-boot/_stubs", "spring-boot/write-only-jackson");

        // Simulate Jackson on the classpath (reflective_serializer = true)
        var report = analyzeWithArtifacts(
                dir, src, List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1"), "write-only-state");

        assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.OrderService#unusedInjected");
    }

    @Test
    void singletonInstantiatedAnnotationRespectsDaggerGuiceGuardAndInlineCustomModels(@TempDir Path dir)
            throws IOException {
        var src = TestModels.copyFixture("spring-boot/singleton-di-guard", dir.resolve("src/main/java"));

        // Without Dagger/Guice: @Singleton type is rooted, only its deadMethod() is flagged
        var micronautReport = analyzeWithArtifacts(dir, src, List.of(), "unwired-code");
        assertThat(micronautReport.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.DeadSingleton#deadMethod()");

        // With Dagger on classpath: @Singleton is NOT a root -> whole DeadSingleton class is flagged
        var daggerReport = analyzeWithArtifacts(dir, src, List.of("com.google.dagger:dagger:2.51"), "unwired-code");
        assertThat(daggerReport.findings())
                .filteredOn(f -> f.key().startsWith("demo."))
                .extracting(Finding.Item::key)
                .containsExactly("demo.DeadSingleton");
    }

    private static Finding.Report analyzeSpringCase(Path dir, String caseName, String... rules) throws IOException {
        TestModels.copyFixtures(dir.resolve("src/main/java"), "spring-boot/_stubs", "spring-boot/" + caseName);
        var model = TestModels.singleUnitModel(dir);
        return Analyzer.analyze(model, Configuration.EMPTY, new TreeSet<>(Set.of(rules)), null, Map.of(), Set.of())
                .report();
    }

    private static Finding.Report analyzeWithArtifacts(
            Path dir, Path src, List<String> externalArtifacts, String rule) {
        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(src))
                .externalArtifacts(externalArtifacts)
                .build();
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of("demo.App"), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, Set.of(rule), null, Map.of(), Set.of())
                .report();
    }
}
