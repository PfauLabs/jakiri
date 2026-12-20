package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Positive and silence-guard tests covering jakiri rules against real javac analysis.
 */
final class RulesSuiteTest {

    @Test
    void unwiredCodeReportsDeadClusterAndHonorsJpmsAndGuards(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir.resolve("cluster"), "rules-suite/unwired-cluster", "unwired-code");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactlyInAnyOrder("demo.DeadA", "demo.DeadB");

        // Published library with JPMS module-info: exported public class stays live, unexported public class is
        // flagged!
        var jpms = analyzeFixture(dir.resolve("jpms"), "rules-suite/unwired-jpms", true, "unwired-code");

        assertThat(jpms.findings()).extracting(Finding.Item::key).containsExactly("demo.internal.HiddenDead");
    }

    @Test
    void singleImplAbstractionSilenceGuards(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/single-impl-functional/Func.java", "single-impl-abstraction");
        assertThat(r.findings()).isEmpty();

        // Published library interface stays silent
        var lib = analyzeFixture(dir.resolve("lib"), "rules-suite/single-impl-lib", true, "single-impl-abstraction");
        assertThat(lib.findings()).isEmpty();
    }

    @Test
    void passThroughSilenceGuardsForOverrideVisibilityJdkDomainAndMethodRef(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/pass-through-guards/App.java", "pass-through");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void silentExceptionAndCauseErasureGuards(@TempDir Path dir) throws IOException {
        var silent =
                analyzeFixture(dir.resolve("s"), "rules-suite/silent-and-cause-guards/App.java", "silent-exception");
        assertThat(silent.findings())
                .hasSize(2); // InterruptedException ignored + log-and-swallow; IOException ignored stays silent

        var erased = analyzeFixture(
                dir.resolve("e"), "rules-suite/silent-and-cause-guards/App.java", "exception-cause-erasure");
        assertThat(erased.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("needlessly wraps unchecked"));
    }

    @Test
    void timeInTestRespectsInjectedClock(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/time-in-test-clock", "time-in-test");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void singleImplAbstractionReportsAndRespectsSecondImpl(@TempDir Path dir) throws IOException {
        var single = analyzeFixture(
                dir.resolve("single"), "rules-suite/single-impl-one/Service.java", "single-impl-abstraction");
        assertThat(single.findings()).hasSize(1);

        var dual = analyzeFixture(
                dir.resolve("dual"), "rules-suite/single-impl-two/Service.java", "single-impl-abstraction");
        assertThat(dual.findings()).isEmpty();
    }

    @Test
    void passThroughReportsHollowWrapperAndSkipsSynchronized(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/pass-through-hollow/App.java", "pass-through");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("#find("));
    }

    @Test
    void passThroughSkipsEncapsulatedPrivateFieldQueryCalledExternally(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/pass-through-encapsulated", "pass-through");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void auditRegressionsDateClockBlockingSubtypesUnbracedIfAndTodoIdentifier(@TempDir Path dir) throws IOException {
        // 1. new Date(), Calendar.getInstance(), Clock.systemUTC() in test assertions; Thread.sleep(Duration.ZERO)
        // ignored
        var timeReport = analyzeFixture(dir.resolve("time"), "rules-suite/audit-legacy-clocks", "time-in-test");
        assertThat(timeReport.findings())
                .extracting(f -> f.message())
                .anyMatch(m -> m.contains("java.util.Date.<init>"))
                .anyMatch(m -> m.contains("java.util.Calendar.getInstance"))
                .anyMatch(m -> m.contains("java.time.Clock.systemUTC"))
                .noneMatch(m -> m.contains("Thread.sleep"));

        // 2. BlockingQueue concrete subtype take() caught; Thread.ofVirtual().start(...) allowed
        var asyncReport = analyzeFixture(dir.resolve("async"), "rules-suite/AsyncApp.java", "blocking-in-async");
        assertThat(asyncReport.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("take"));

        // 3. Unbraced if write-only field does NOT attach unsafe DeleteWriteOnly autofix
        var writeOnly = analyzeFixture(
                dir.resolve("unbraced"), "rules-suite/unbraced-write-only/Guard.java", "write-only-state");
        assertThat(writeOnly.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.autofix()).isNull());

        // 4. List<Todo> getTodos() is NOT flagged as fake-implementation
        var fakeReport = analyzeFixture(dir.resolve("todo"), "rules-suite/TodoService.java", "fake-implementation");
        assertThat(fakeReport.findings()).isEmpty();
    }

    @Test
    void overwideContractReportsNullableAndOptional(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/overwide-contract", "overwide-contract");

        assertThat(r.findings())
                .hasSize(2)
                .anySatisfy(f -> assertThat(f.key()).contains("param:name"))
                .anySatisfy(f -> assertThat(f.key()).contains("alwaysPresent").endsWith("#return"));
    }

    @Test
    void writeOnlyStateReportsAndSkipsAliasedParameterCollection(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/write-only-state/App.java", "write-only-state");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.App#deadLog");
    }

    @Test
    void inertConfigFieldReportsUnusedValueField(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/inert-config-value", "inert-config-field");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.App#deadKnob");
    }

    @Test
    void silentExceptionAndCauseErasure(@TempDir Path dir) throws IOException {
        var silent = analyzeFixture(dir.resolve("s"), "rules-suite/silent-and-cause/App.java", "silent-exception");
        assertThat(silent.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("interrupt"));

        var erased =
                analyzeFixture(dir.resolve("e"), "rules-suite/silent-and-cause/App.java", "exception-cause-erasure");
        assertThat(erased.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("erases the stack trace"));
    }

    @Test
    void blockingInAsyncReportsCommonPoolAndSkipsVirtualThread(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/blocking-common-pool/App.java", "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Thread.sleep"));
    }

    @Test
    void timeInTestReportsSleepAndAssertionClockWhileSkippingFixtureAndPollingLoop(@TempDir Path dir)
            throws IOException {
        var r = analyzeFixture(dir, "rules-suite/time-in-test-flaky", "time-in-test");
        assertThat(r.findings())
                .hasSize(2)
                .extracting(Finding.Item::message)
                .anyMatch(m -> m.contains("Thread.sleep"))
                .anyMatch(m -> m.contains("Instant.now"));
    }

    @Test
    void architectureRulesPackageCycleLongFileWideDirectory(@TempDir Path dir) throws IOException {
        var cycle = analyzeFixture(dir.resolve("cycle"), "rules-suite/package-cycle", "package-cycle");
        assertThat(cycle.findings()).hasSize(1);

        var big = new StringBuilder("package demo;\npublic class Big {\n");
        for (var i = 0; i < 820; i++) {
            big.append("    int f").append(i).append(" = ").append(i).append(";\n");
        }
        big.append("}\n");
        var longFile = analyzeSingleProject(
                dir.resolve("long"), Map.of("demo/Big.java", big.toString()), Map.of(), false, "long-file");
        assertThat(longFile.findings()).hasSize(1);

        var many = new TreeMap<String, String>();
        for (var i = 0; i < 32; i++) {
            many.put("demo/C" + i + ".java", "package demo; public class C" + i + " {}");
        }
        var wide = analyzeSingleProject(dir.resolve("wide"), many, Map.of(), false, "wide-directory");
        assertThat(wide.findings()).hasSize(1);
    }

    @Test
    void blockingInAsyncDetectsReactorAndSkipsBoundedElastic(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/blocking-reactor", "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Files.readString", "reactor"));
    }

    @Test
    void singleImplAbstractionStaysSilentWhenMockedWithMockito(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/single-impl-mockito", "single-impl-abstraction");
        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.UnmockedPort");
    }

    @Test
    void unwiredCodeRootsSpringServiceButFlagsUnreferencedDaggerInject(@TempDir Path dir) throws IOException {
        // Simulate dagger-2.51.jar on unit classpath so Dagger/Guice non-root semantics activate
        var fakeDaggerJar = dir.resolve("libs/dagger-2.51.jar");
        Files.createDirectories(fakeDaggerJar.getParent());
        try (var zos = new ZipOutputStream(Files.newOutputStream(fakeDaggerJar))) {
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        var report = analyzeFixture(
                dir,
                "rules-suite/spring-vs-dagger",
                false,
                Configuration.EMPTY,
                List.of(fakeDaggerJar),
                List.of(),
                21,
                Set.of("unwired-code"));

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .contains("demo.UnreferencedDaggerBean")
                .doesNotContain("demo.SpringScannedBean");
    }

    @Test
    void inertConfigFieldChecksSpringConfigurationPropertiesRecord(@TempDir Path dir) throws IOException {
        var r = analyzeFixture(dir, "rules-suite/inert-config-record", "inert-config-field");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.AppProps#deadTimeout");
    }

    @Test
    void corpusPrecisionRegressionGuards(@TempDir Path dir) throws IOException {
        // 1. TYPE_USE @Nullable on array element (`@Nullable String[]`) must NOT fire overwide-contract
        var nullableArr =
                analyzeFixture(dir.resolve("nullable-arr"), "rules-suite/corpus-nullable-arr", "overwide-contract");
        assertThat(nullableArr.findings()).isEmpty();

        // 2. Anonymous class + named class = 2 implementations -> single-impl-abstraction stays silent
        var anonImpl = analyzeFixture(
                dir.resolve("anon-impl"), "rules-suite/corpus-anon-impl/App.java", "single-impl-abstraction");
        assertThat(anonImpl.findings()).isEmpty();

        // 3. Pass-through skips parameter-narrowing overloads and multi-field private delegates
        var ptGuards = analyzeFixture(dir.resolve("pt-guards"), "rules-suite/PassGuards.java", "pass-through");
        assertThat(ptGuards.findings()).isEmpty();

        // 4. Silent-exception skips observer error callbacks, NoSuchFileException probes, and close() cleanup logs
        var silentGuards =
                analyzeFixture(dir.resolve("silent-guards"), "rules-suite/SilentGuards.java", "silent-exception");
        assertThat(silentGuards.findings()).isEmpty();

        // 5. Exception cause erasure skips ignored parse translations, still flags e.getMessage() erasure
        var causeGuards =
                analyzeFixture(dir.resolve("cause-guards"), "rules-suite/CauseGuards.java", "exception-cause-erasure");
        assertThat(causeGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badErasure"));

        // 6. Inert-config-field recognizes super-interface polymorphic reads and @Requires property refs
        var cfgGuards =
                analyzeFixture(dir.resolve("cfg-guards"), "rules-suite/corpus-cfg-guards", "inert-config-field");
        assertThat(cfgGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.ProviderConfig#deadSetting");

        // 7. JVM cache-line padding fields (`p10..p13`) stay silent in unwired-code
        var padGuards = analyzeFixture(dir.resolve("pad-guards"), "rules-suite/RingBuffer.java", "unwired-code");
        assertThat(padGuards.findings()).extracting(Finding.Item::key).containsExactly("demo.RingBuffer#deadField");

        // 8. Immutable class UOE stays silent in fake-implementation; plain/TODO UOE still fires
        var immutGuards =
                analyzeFixture(dir.resolve("immut-guards"), "rules-suite/ImmutableSet.java", "fake-implementation");
        assertThat(immutGuards.findings()).extracting(Finding.Item::key).containsExactly("demo.RegularService#stub()");

        // 9. CompletableFuture.allOf(...).thenApply(v -> list.stream().map(CompletableFuture::join)) stays silent
        var allOfGuards = analyzeFixture(dir.resolve("allof-guards"), "rules-suite/AllOf.java", "blocking-in-async");
        assertThat(allOfGuards.findings()).isEmpty();

        // 10. JUnit @MethodSource keeps referenced factory methods alive across inheritance; unreferenced still fires
        var methodSourceGuards =
                analyzeFixture(dir.resolve("method-source-guards"), "rules-suite/corpus-method-source", "unwired-code");
        assertThat(methodSourceGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.BaseFixture#trulyUnused()");

        // 11. Cause-wrapping helper returning Throwable stays silent; String-formatting helper still fires
        var wrapHelperGuards = analyzeFixture(
                dir.resolve("wrap-helper-guards"), "rules-suite/WrapHelper.java", "exception-cause-erasure");
        assertThat(wrapHelperGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badWrap"));

        // 12. Domain try* probe, clone() CloneNotSupportedException, and Files.delete cleanup stay silent;
        // generic try* catching Exception still fires
        var silentDomainGuards = analyzeFixture(
                dir.resolve("silent-domain-guards"), "rules-suite/SilentDomain.java", "silent-exception");
        assertThat(silentDomainGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("tryGenericBad"));

        // 13. time-in-test skips @Timeout tests, lambda callbacks, @Override stubs, and SUT input Instant.now();
        // still flags real flaky Thread.sleep in asserting test and fluent assertThat(x).isBefore(Instant.now())
        var timeGuards = analyzeFixture(dir.resolve("time-guards"), "rules-suite/corpus-time-guards", "time-in-test");
        assertThat(timeGuards.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).containsAnyOf("flakySleep", "flakyWallClockAssertion"))
                .hasSize(2);

        // 14. silent-exception skips structured best-effort log(e), logged fallback, commented empty catch,
        // and anonymous clone(); still flags log(e.getMessage()) without e, printStackTrace(), bare/TODO empty catch,
        // and unlogged silent fallback
        var silentPrecisionGuards = analyzeFixture(
                dir.resolve("silent-precision-guards"), "rules-suite/SilentPrecision.java", "silent-exception");
        assertThat(silentPrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .hasSize(5)
                .allSatisfy(k -> assertThat(k)
                        .containsAnyOf(
                                "badMessageOnlyLog",
                                "badPrintStackTrace",
                                "badBareEmpty",
                                "badTodoEmpty",
                                "badSilentFallback"));

        // 15. fake-implementation skips bare @Override UOE (optional iterator/sequence contract),
        // still flags @Override UOE("TODO"), @Override empty TODO, and non-@Override bare UOE
        var fakePrecisionGuards = analyzeFixture(
                dir.resolve("fake-precision-guards"), "rules-suite/FakePrecision.java", "fake-implementation");
        assertThat(fakePrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.FakePrecision#limit()", "demo.FakePrecision#sync()", "demo.FakePrecision#ownStub()");

        // 16. exception-cause-erasure skips narrow domain parse translation without e,
        // still flags broad/infra catch (IOException) and message-copying catch without cause
        var causePrecisionGuards = analyzeFixture(
                dir.resolve("cause-precision-guards"), "rules-suite/CausePrecision.java", "exception-cause-erasure");
        assertThat(causePrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .hasSize(2)
                .allSatisfy(k -> assertThat(k).containsAnyOf("badInfraErasure", "badMessageCopy"));

        // 17. Spring @Bean/@PostConstruct pass-throughs, @ConditionalOnProperty(prefix, name),
        // and nested @ConfigurationProperties setters stay silent
        assertThat(analyzeFixture(dir.resolve("spring-pt"), "rules-suite/corpus-spring-guards", "pass-through")
                        .findings())
                .isEmpty();
        assertThat(analyzeFixture(dir.resolve("spring-cfg"), "rules-suite/corpus-spring-guards", "inert-config-field")
                        .findings())
                .isEmpty();
        assertThat(analyzeFixture(dir.resolve("spring-uw"), "rules-suite/corpus-spring-guards", "unwired-code")
                        .findings())
                .noneMatch(f -> f.key().contains("setModel"));
    }

    @Test
    void annotationProcessorGeneratedMapperAndSpringDataProjectionsStayLive(@TempDir Path dir) throws IOException {
        // 1. Annotation processor generating *MapperImpl (MapStruct pattern) keeps projection getters live
        //    even without any reflective serializer on the classpath, and does not trigger single-impl-abstraction.
        var apRoot = dir.resolve("ap-mapper");
        var apJar = buildMiniMapperApJar(apRoot.resolve("ap-build"));
        var apModel = TestModels.singleProjectFixtureModel(
                apRoot, "rules-suite/ap-mapper", false, List.of(), List.of(apJar), 21);
        var apReport = Analyzer.analyze(
                        apModel,
                        Configuration.EMPTY,
                        Set.of("unwired-code", "single-impl-abstraction", "unused-contract-member"),
                        null,
                        Map.of(),
                        Set.of())
                .report();
        assertThat(apReport.findings())
                .noneMatch(f -> f.key().contains("GrantRepairCandidateProjection"))
                .noneMatch(f -> f.rule().name().equals("single-impl-abstraction")
                        && f.key().contains("PlainContract"))
                .anyMatch(f -> f.rule().name().equals("unwired-code") && f.key().contains("trulyDeadHelper"));

        // Dry-run fix must touch only trulyDeadHelper, never projection getters
        var fixSummary = Fix.run(apRoot, apModel, Configuration.EMPTY, Set.of("unwired-code"), null, true, true);
        assertThat(fixSummary.fixedFindings()).isEqualTo(1);
        assertThat(fixSummary.touchedFiles()).isEqualTo(1);

        // 2. Spring Data / reflective zero-implementation interface projections stay live across modules
        //    even without MapStruct or any static getter call.
        var projRoot = dir.resolve("spring-proj");
        var modelSrc = TestModels.copyFixture("rules-suite/spring-proj/model", projRoot.resolve("model/src/main/java"));
        var appSrc = TestModels.copyFixture("rules-suite/spring-proj/app", projRoot.resolve("app/src/main/java"));
        var fakeSpringDataJar = projRoot.resolve("spring-data-jpa-3.3.0.jar");
        try (var zos = new ZipOutputStream(Files.newOutputStream(fakeSpringDataJar))) {
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var modelUnit = TestModels.unitBuilder(":model", "main")
                .javaDirs(List.of(modelSrc))
                .build();
        var appUnit = TestModels.unitBuilder(":app", "main")
                .javaDirs(List.of(appSrc))
                .classpath(List.of(fakeSpringDataJar))
                .dependencies(List.of(":model/main"))
                .build();
        var projModel = new BuildModel(projRoot, List.of(modelUnit, appUnit), Set.of(), List.of(), List.of());
        var projReport = Analyzer.analyze(
                        projModel, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                .report();
        assertThat(projReport.findings()).extracting(Finding.Item::key).containsExactly("demo.proj.DeadProjection");
    }

    @Test
    void overwideVisibilitySkipsConstraintValidatorsAndClassLiteralReflectiveTypes(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(
                dir.resolve("validator"), "rules-suite/overwide-visibility-validator", "overwide-visibility");
        assertThat(report.findings())
                .noneMatch(f -> f.key().contains("NotBlankIfNotNullValidator"))
                .noneMatch(f -> f.key().contains("ReflectiveHandler"))
                .anyMatch(f -> f.key().equals("demo.validation.RegularHelper"));
    }

    @Test
    void graphqlSchemaFieldsKeepMatchingGettersLiveWhileReportingTrulyDeadGetters(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(
                dir.resolve("graphql-app"), "rules-suite/graphql-schema", "unwired-code", "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.graphql.Listener#getTrulyDeadGetter()");
    }

    @Test
    void graphqlSchemaMatchesGettersEvenWhenSchemaTypeNameDiffersFromJavaClassName(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(
                dir.resolve("graphql-renamed"), "rules-suite/graphql-renamed", "unwired-code", "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.salt.LoadBalancerInstallation.Listener#getNeverInSchema()");
    }

    @Test
    void writeOnlyStateExemptsFeignQueryMapAndReflectivePayloadParameters(@TempDir Path dir) throws IOException {
        var report =
                analyzeFixture(dir.resolve("feign-qm"), "rules-suite/write-only-feign-querymap", "write-only-state");
        assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.App#trulyWriteOnly");
    }

    private static Path buildMiniMapperApJar(Path workDir) throws IOException {
        var apSrc = TestModels.copyFixture("rules-suite/ap-mapper-processor/MiniMapperAp.java", workDir.resolve("src"));
        var apClasses = workDir.resolve("classes");
        Files.createDirectories(apClasses);
        var apJava = apSrc.resolve("testap/MiniMapperAp.java");
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var fm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            var ok = compiler.getTask(
                            null,
                            fm,
                            null,
                            List.of("-d", apClasses.toString(), "--release", "21"),
                            null,
                            fm.getJavaFileObjects(apJava))
                    .call();
            assertThat(ok).isTrue();
        }
        var jar = workDir.resolve("mini-mapper-ap.jar");
        try (var zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/services/javax.annotation.processing.Processor"));
            zos.write("testap.MiniMapperAp\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("testap/MiniMapperAp.class"));
            zos.write(Files.readAllBytes(apClasses.resolve("testap/MiniMapperAp.class")));
            zos.closeEntry();
        }
        return jar;
    }
}
