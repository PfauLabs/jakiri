package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LombokAndCacheIssuesTest {

    // Issue #47: Lombok @UtilityClass must not root its members via the synthetic @SuppressWarnings("all") constructor
    @Test
    void issue47_lombokUtilityClassMembersAreNotRooted(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var model =
                TestModels.singleProjectFixtureModel(dir, "lombok-cache/issue47-utility-class", false, jars, jars, 21);
        var result = Analyzer.analyze(
                model,
                Configuration.EMPTY,
                new TreeSet<>(Set.of("overwide-contract", "unwired-code")),
                null,
                Map.of(),
                Set.of());

        assertThat(result.program().rootKeys)
                .doesNotContain(
                        "demo.Texts",
                        "demo.Texts#suffixes(java.lang.String,java.lang.Integer)",
                        "demo.Texts#label()",
                        "demo.Texts#unusedHelper()")
                .contains("demo.Texts#explicitlySuppressedHelper()");

        assertThat(result.report().findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "overwide-contract:demo.Texts#suffixes(java.lang.String,java.lang.Integer)#param:limit",
                        "overwide-contract:demo.Texts#label()#return",
                        "unwired-code:demo.Texts#unusedHelper()");
    }

    // Issue #47: Even when lombok.addLombokGeneratedAnnotation = false, @UtilityClass must not root members or flag
    // synthetic ctor
    @Test
    void issue47_lombokUtilityClassWithoutLombokGeneratedAnnotation(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("lombok.config"), """
                config.stopBubbling = true
                lombok.addLombokGeneratedAnnotation = false
                """);
        var report = TestModels.analyzeLombokFixture(
                dir, "lombok-cache/issue47-no-generated", "overwide-contract", "unwired-code");

        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "overwide-contract:demo.Texts#label()#return", "unwired-code:demo.Texts#unusedHelper()");
    }

    // Issue #48: Guava Cache / LoadingCache write-only fields must be reported, while read caches stay silent
    @Test
    void issue48_reportsWriteOnlyGuavaCacheAndSkipsReadGuavaCache(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(dir, "lombok-cache/issue48-guava-cache", "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder("demo.Registry#WRITE_ONLY_PUT", "demo.Registry#WRITE_ONLY_MULTI");
    }

    // Issue #48: Caffeine Cache / AsyncCache write-only fields must be reported, while read caches stay silent
    @Test
    void issue48_reportsWriteOnlyOwnedCaffeineCacheAndAsyncCache(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(dir, "lombok-cache/issue48-caffeine-cache", "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder("demo.CaffeineRegistry#DEAD_CACHE", "demo.CaffeineRegistry#DEAD_ASYNC");
    }
}
