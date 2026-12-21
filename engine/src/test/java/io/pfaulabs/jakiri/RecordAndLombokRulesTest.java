package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RecordAndLombokRulesTest {
    private static final Set<String> LOMBOK_RULES = Set.of(
            "lombok-utility-class",
            "lombok-logger",
            "lombok-data-class",
            "lombok-constructor",
            "lombok-accessor",
            "lombok-standard-methods",
            "lombok-builder");

    private static Finding.Report analyzeLombok(Path dir, String fixturePath, boolean isLibrary, Set<String> rules)
            throws IOException {
        var jars = List.of(lombokJar());
        return TestModels.analyzeFixture(dir, fixturePath, isLibrary, Configuration.EMPTY, jars, jars, 21, rules);
    }

    @Nested
    class ClassCouldBeRecordTests {
        @Test
        void flagsImmutableDataCarriersIncludingCompactCtorValidationAndBeanGettersInApp(@TempDir Path dir)
                throws IOException {
            var report = TestModels.analyzeFixture(dir, "record-lombok/record-candidates", "class-could-be-record");

            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.Point", "demo.Pair");
        }

        @Test
        void staysSilentOnSubclassesMutableEncapsulatedFrameworkAndPublicBeanLibrary(@TempDir Path dir)
                throws IOException {
            var report =
                    TestModels.analyzeFixture(dir, "record-lombok/record-exclusions", true, "class-could-be-record");

            // Only PublicFluentApi should be flagged in a published library (no breaking rename!)
            assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.PublicFluentApi");
        }

        @Test
        void staysSilentOnJava11Unit(@TempDir Path dir) throws IOException {
            var report = TestModels.analyzeFixture(
                    dir,
                    "record-lombok/java11-point",
                    false,
                    Configuration.EMPTY,
                    List.of(),
                    List.of(),
                    11,
                    Set.of("class-could-be-record"));

            assertThat(report.findings()).isEmpty();
        }

        @Test
        void staysSilentOnNonFinalPublishedLibraryClassesArrayFieldsAndThrowingCtors(@TempDir Path dir)
                throws IOException {
            var libReport = TestModels.analyzeFixture(
                    dir.resolve("lib"), "record-lombok/audit-record-exclusions", true, "class-could-be-record");
            assertThat(libReport.findings()).extracting(Finding.Item::key).containsExactly("demo.FinalPublishedApi");

            var appReport = TestModels.analyzeFixture(
                    dir.resolve("app"), "record-lombok/audit-record-exclusions", false, "class-could-be-record");
            assertThat(appReport.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.FinalPublishedApi", "demo.NonFinalPublishedApi");
        }
    }

    @Nested
    class LombokRulesWithRealAnnotationProcessorTests {
        @Test
        void emitsZeroLombokFindingsWhenLombokNotOnAnnotationProcessorPath(@TempDir Path dir) throws IOException {
            var report = TestModels.analyzeFixture(
                    dir,
                    "record-lombok/no-lombok-ap",
                    false,
                    Configuration.EMPTY,
                    List.of(),
                    List.of(),
                    21,
                    LOMBOK_RULES);

            assertThat(report.findings()).isEmpty();
        }

        @Test
        void detectsAllSevenLombokRulesAndHasZeroFalsePositivesOnLombokGeneratedCodeWithoutConfig(@TempDir Path dir)
                throws IOException {
            // Note: NO lombok.config in tempDir — Lombok does NOT add @lombok.Generated!
            var report = analyzeLombok(dir, "record-lombok/all-seven-rules", false, allNewRules());

            assertThat(report.findings())
                    .extracting(f -> f.rule().name() + ":" + f.key())
                    .containsExactlyInAnyOrder(
                            "lombok-utility-class:demo.HandUtil",
                            "lombok-logger:demo.OrderService#log",
                            "lombok-constructor:demo.OrderService#<init>(java.lang.String)",
                            "lombok-data-class:demo.MutableDto",
                            "lombok-accessor:demo.PartialCarrier",
                            "lombok-standard-methods:demo.PartialCarrier",
                            "lombok-builder:demo.HttpRequest.Builder",
                            "class-could-be-record:demo.Coord");

            // Verify @Accessors(chain = true) mentioned for chained setters in MutableDto
            var dataFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-data-class"))
                    .findFirst()
                    .orElseThrow();
            assertThat(dataFinding.fix()).contains("@Data").contains("@Accessors(chain = true)");

            // Verify @Log suggested for JUL logger
            var logFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-logger"))
                    .findFirst()
                    .orElseThrow();
            assertThat(logFinding.fix()).contains("@Log");

            // Verify @RequiredArgsConstructor preferred over @AllArgsConstructor
            var ctorFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-constructor"))
                    .findFirst()
                    .orElseThrow();
            assertThat(ctorFinding.fix()).contains("@RequiredArgsConstructor");
        }

        @Test
        void avoidsCorpusFalsePositivesAndPreservesAccessorVisibilityAndStyles(@TempDir Path dir) throws IOException {
            var report = analyzeLombok(dir, "record-lombok/corpus-false-positives", true, allNewRules());

            // No @NoArgsConstructor on DomainException, no @ToString on CustomToString, no @Value on TxHandle
            assertThat(report.findings()).noneMatch(f -> f.key().contains("DomainException"));
            assertThat(report.findings()).noneMatch(f -> f.rule().name().equals("lombok-standard-methods"));
            assertThat(report.findings()).noneMatch(f -> f.rule().name().equals("lombok-data-class"));

            // TxHandle gets @RequiredArgsConstructor + @Getter instead of @Value
            assertThat(report.findings())
                    .anyMatch(f -> f.rule().name().equals("lombok-constructor")
                            && f.key().contains("TxHandle"))
                    .anyMatch(f ->
                            f.rule().name().equals("lombok-accessor") && f.key().contains("TxHandle"));

            // MixedAccessors separates standard `@Getter` (defaultId, isResolved), fluent `@Getter @Accessors(fluent =
            // true)`
            // (hasProvider), package-private `@Getter(AccessLevel.PACKAGE)` (tag), and `@Setter(AccessLevel.PACKAGE)`
            // (tag)
            var mixedAcc = report.findings().stream()
                    .filter(f ->
                            f.rule().name().equals("lombok-accessor") && f.key().contains("MixedAccessors"))
                    .findFirst()
                    .orElseThrow();
            assertThat(mixedAcc.fix())
                    .contains("field-level `@Getter` on `defaultId`, `isResolved`")
                    .contains("field-level `@Getter @Accessors(fluent = true)` on `hasProvider`")
                    .contains("field-level `@Getter(AccessLevel.PACKAGE)` on `tag`")
                    .contains("class-level `@Setter(AccessLevel.PACKAGE)`");
        }

        @Test
        void staysSilentOnConstructorsDeclaringThrowsWhilePreservingConstructorCounts(@TempDir Path dir)
                throws IOException {
            var rules =
                    Set.of("lombok-constructor", "lombok-data-class", "lombok-utility-class", "class-could-be-record");
            var report = analyzeLombok(dir, "record-lombok/throws-ctors", false, rules);

            assertThat(report.findings())
                    .extracting(f -> f.rule().name() + ":" + f.key())
                    .containsExactlyInAnyOrder(
                            "lombok-constructor:demo.ThrowsCtors.ThrowingNoArg#<init>(int)",
                            "lombok-constructor:demo.ThrowsCtors.PlainNoArgWithThrowingOverload#<init>()");
        }
    }

    @Nested
    class InfoSeverityAndIgnoreProfilesTests {
        @Test
        void infoOnlyFindingsExitCleanAndRenderInfoInTextJsonAndNoteInSarif(@TempDir Path dir) throws IOException {
            Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"info-demo\"\n");
            var srcDir = TestModels.copyFixtures(
                    dir.resolve("src/main/java"),
                    "record-lombok/all-seven-rules/demo/HttpRequest.java",
                    "record-lombok/info-severity/initial");

            var modelDir = dir.resolve("model");
            var lombokArray = "[\"" + lombokJar().toString().replace("\\", "\\\\") + "\"]";
            TestModels.writeModelJson(modelDir, "root.json", ":", dir, srcDir, "[]", false, lombokArray, lombokArray);

            // INFO-only exits 0 while still rendering text output
            var textOut = runCheck(dir, modelDir, "text", List.of(), List.of("lombok-builder"), true);
            assertThat(textOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            assertThat(textOut.stdout()).contains("info[lombok-builder]").contains("\u001B[1;36minfo[lombok-builder]");

            // JSON emits "severity": "info"
            var jsonOut = runCheck(dir, modelDir, "json", List.of(), List.of("lombok-builder"), false);
            assertThat(jsonOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            var json = Json.parseObject(jsonOut.stdout());
            assertThat(json.intOr("count", -1)).isEqualTo(1);
            var f0 = (Json.Obj) json.array("findings").items().get(0);
            assertThat(f0.requireString("severity")).isEqualTo("info");

            // SARIF maps INFO to "note"
            var sarifOut = runCheck(dir, modelDir, "sarif", List.of(), List.of("lombok-builder"), false);
            assertThat(sarifOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            var sarif = Json.parseObject(sarifOut.stdout());
            var run = (Json.Obj) sarif.array("runs").items().get(0);
            var r0 = (Json.Obj) run.array("results").items().get(0);
            assertThat(r0.requireString("level")).isEqualTo("note");

            // --ignore-profile lombok suppresses the finding cleanly
            var ignored = runCheck(
                    dir, modelDir, "text", List.of("lombok", "architecture", "experimental"), List.of(), false);
            assertThat(ignored.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            assertThat(ignored.stdout()).doesNotContain("lombok-builder");

            // Mixed INFO + WARNING exits 1 (EXIT_FINDINGS)
            TestModels.copyFixture("record-lombok/info-severity/mixed", srcDir);
            var mixed = runCheck(
                    dir, modelDir, "text", List.of(), List.of("lombok-builder", "lombok-utility-class"), false);
            assertThat(mixed.exitCode()).isEqualTo(EngineRunner.EXIT_FINDINGS);
            assertThat(mixed.stdout()).contains("info[lombok-builder]", "warning[lombok-utility-class]");
        }

        private static Outcome runCheck(
                Path dir,
                Path modelDir,
                String format,
                List<String> ignoreProfiles,
                List<String> only,
                boolean useColor) {
            return EngineRunner.execute(
                    Request.builder()
                            .projectRoot(dir.toString())
                            .modelDir(modelDir.toString())
                            .format(format)
                            .ignoreProfiles(ignoreProfiles)
                            .only(only)
                            .build(),
                    useColor,
                    false);
        }

        @Test
        void ignoreProfilesConfigAndValidation(@TempDir Path dir) throws IOException {
            Files.writeString(dir.resolve("jakiri.toml"), """
                    ignore_profiles = ["lombok"]

                    [rules.lombok-logger]
                    enabled = true
                    """);

            var cfg = Config.resolve(dir, null);
            assertThat(cfg.ignoreProfiles()).containsExactly("lombok");

            var selected = Config.selectRules(cfg, null, List.of(), List.of(), List.of());
            assertThat(selected)
                    .contains("unwired-code", "class-could-be-record", "lombok-logger")
                    .doesNotContain("lombok-utility-class", "lombok-data-class", "lombok-builder");

            // CLI --ignore-profile overrides config ignore_profiles
            var cliOverride = Config.selectRules(cfg, null, List.of("experimental"), List.of(), List.of());
            assertThat(cliOverride)
                    .contains("lombok-utility-class", "unwired-code")
                    .doesNotContain("pass-through", "silent-exception");

            // Rejects "all" and unknown profile names
            assertThatThrownBy(
                            () -> Config.selectRules(Configuration.EMPTY, null, List.of("all"), List.of(), List.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("unknown ignored profile");
            assertThatThrownBy(
                            () -> Config.selectRules(Configuration.EMPTY, null, List.of("bogus"), List.of(), List.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("unknown ignored profile");
        }
    }

    private static Set<String> allNewRules() {
        var rules = new TreeSet<>(LOMBOK_RULES);
        rules.add("class-could-be-record");
        return rules;
    }
}
