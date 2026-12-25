package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.SilentExceptionRule;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import io.pfaulabs.jakiri.semantic.Facts.FileFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.ResourceFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SilentExceptionIssuesTest {

    @Test
    void issue29ObservableSideEffectingCallsBeforeReturnStaySilentWhilePureFallbacksFire(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "silent-exception/issue29-side-effecting-calls", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok"))
                .hasSize(11)
                .anySatisfy(k -> assertThat(k).contains("badBareVoidReturn"))
                .anySatisfy(k -> assertThat(k).contains("badBareFalseReturn"))
                .anySatisfy(k -> assertThat(k).contains("badBareListOfReturn"))
                .anySatisfy(k -> assertThat(k).contains("badBareCollectionsEmptyListReturn"))
                .anySatisfy(k -> assertThat(k).contains("badBareOptionalEmptyReturn"))
                .anySatisfy(k -> assertThat(k).contains("badPrintStackTraceThenNull"))
                .anySatisfy(k -> assertThat(k).contains("badSystemErrThenFalse"))
                .anySatisfy(k -> assertThat(k).contains("badPureGetterNoOpThenNull"))
                .anySatisfy(k -> assertThat(k).contains("badPureJdkFactoryNoOpThenNull"))
                .anySatisfy(k -> assertThat(k).contains("badPureLocalContainerThenNull"))
                .anySatisfy(k -> assertThat(k).contains("badUnusedExceptionMessageLocalThenNull"));
    }

    @Test
    void issue31InterruptedExceptionRestoringInterruptFlagIsNotFlaggedOnAnyExit(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "silent-exception/issue31-interrupted-restore", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok"))
                .hasSize(3)
                .anySatisfy(k -> assertThat(k).contains("badReturnVoidWithoutInterrupt"))
                .anySatisfy(k -> assertThat(k).contains("badReturnFalseWithoutInterrupt"))
                .anySatisfy(k -> assertThat(k).contains("badCollaboratorWithoutInterrupt"));
        assertThat(report.findings())
                .allSatisfy(f -> assertThat(f.message()).contains("drops the thread interrupt status"));
    }

    @Test
    void issue32UnnamedCatchVariableInJavacAstIsIgnoredExceptInterrupted(@TempDir Path dir) throws IOException {
        var mainSrc = copyFixture("silent-exception/issue32-unnamed-catch", dir.resolve("src/main/java"));

        var feature = Runtime.version().feature();
        var release = Math.max(feature, 21);
        var relStr = Integer.toString(release);
        var compilerArgs = feature >= 22 ? List.<String>of() : List.of("--enable-preview");

        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(mainSrc))
                .release(release)
                .sourceCompatibility(relStr)
                .targetCompatibility(relStr)
                .compilerArgs(compilerArgs)
                .build();
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                        model, Configuration.EMPTY, new TreeSet<>(Set.of("silent-exception")), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings()).hasSize(1).first().satisfies(f -> {
            assertThat(f.key()).contains("badUnnamedInterruptedDropped");
            assertThat(f.message())
                    .contains("`catch (java.lang.InterruptedException _)`")
                    .doesNotContain("java.lang.InterruptedException )");
        });
    }

    @Test
    void issue32EmptyVarNameInCatchFactIsTreatedAsUnnamedAndFormattedAsUnderscore() {
        var file = "src/main/java/demo/App.java";
        var ignoredEmpty = CatchFact.builder()
                .fromDeclKey("demo.App#ok()")
                .pos(new Pos(file, 0, 10, 5, 1, 5, 11))
                .caughtTypes(List.of("java.lang.IllegalArgumentException"))
                .varName("")
                .isEmpty(true)
                .build();
        var droppedInterrupt = CatchFact.builder()
                .fromDeclKey("demo.App#bad()")
                .pos(new Pos(file, 20, 30, 10, 1, 10, 11))
                .caughtTypes(List.of("java.lang.InterruptedException"))
                .varName("")
                .isEmpty(true)
                .isInterruptedException(true)
                .build();
        var unit = UnitFacts.builder()
                .unitId(":/main")
                .projectPath(":")
                .sourceSet("main")
                .effectiveLanguageLevel(22)
                .files(List.of(new FileFact(file, "demo", 20, false, false, List.of(), List.of(), List.of(0))))
                .catches(List.of(ignoredEmpty, droppedInterrupt))
                .build();
        var emptyRefs = ExternalRefs.builder().build();
        var program = Program.build(
                new ProgramFacts(
                        List.of(unit),
                        Set.of(),
                        List.of(),
                        List.of(),
                        emptyRefs,
                        List.of(),
                        ResourceFacts.EMPTY,
                        List.of()),
                Config.resolveModels(Path.of("."), Configuration.EMPTY));

        var findings = SilentExceptionRule.check(program, Rules.require("silent-exception"));
        assertThat(findings).hasSize(1).first().satisfies(f -> {
            assertThat(f.key()).contains("demo.App#bad()");
            assertThat(f.message())
                    .contains("`catch (java.lang.InterruptedException _)`")
                    .doesNotContain("java.lang.InterruptedException )");
        });
    }

    @Test
    void issue46NonReportingStateMutationBeforeReturnIsFlaggedWhileReportingCollaboratorsStaySilent(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "silent-exception/issue46-non-reporting-mutation", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok"))
                .hasSize(8)
                .anySatisfy(k -> assertThat(k).contains("badClearsCacheMap"))
                .anySatisfy(k -> assertThat(k).contains("badResetsState"))
                .anySatisfy(k -> assertThat(k).contains("badClosesConnection"))
                .anySatisfy(k -> assertThat(k).contains("badRemovesFromList"))
                .anySatisfy(k -> assertThat(k).contains("badClearsEvenOnReporter"))
                .anySatisfy(k -> assertThat(k).contains("badUnrelatedHelperMutation"))
                .anySatisfy(k -> assertThat(k).contains("badPlainReturn"))
                .anySatisfy(k -> assertThat(k).contains("badLocalContainerWithExceptionMessage"));
    }

    @Test
    void issue52MessageOnlyLogReportedInNonBoundaryLambdasAndNonOverrideRunMethods(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "silent-exception/issue52-message-only-log", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok").doesNotContain("Ok"))
                .hasSize(7)
                .anySatisfy(k -> assertThat(k).contains("badDirect"))
                .anySatisfy(k -> assertThat(k).contains("badConsumerLambda"))
                .anySatisfy(k -> assertThat(k).contains("badResponseCallbackLambda"))
                .anySatisfy(k -> assertThat(k).contains("#run(demo.App.Step)"))
                .anySatisfy(k -> assertThat(k).contains("#run()"))
                .anySatisfy(k -> assertThat(k).contains("badAttempt"))
                .anySatisfy(k -> assertThat(k).contains("#main("));
    }

    @Test
    void issue53CompletableFutureCompletedFutureAndStageFallbacksAreReported(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "silent-exception/issue53-completable-future", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok"))
                .hasSize(8)
                .anySatisfy(k -> assertThat(k).contains("badPrintThenCompletedFalse"))
                .anySatisfy(k -> assertThat(k).contains("badSilentCompletedFalse"))
                .anySatisfy(k -> assertThat(k).contains("badSilentCompletedNull"))
                .anySatisfy(k -> assertThat(k).contains("badSilentCompletedEmptyList"))
                .anySatisfy(k -> assertThat(k).contains("badSilentCompletedOptionalEmpty"))
                .anySatisfy(k -> assertThat(k).contains("badSilentCompletedStageFalse"))
                .anySatisfy(k -> assertThat(k).contains("badPrintThenCompletedStageNull"))
                .anySatisfy(k -> assertThat(k).contains("badStaticImportCompletedFutureZero"));
    }

    @Test
    void auditC1AndC2LogWithoutThrowableOnFallbackAndLoggingReceivers(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "silent-exception-issues/c1-c2-log-fallback", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok").doesNotContain("Ok"))
                .hasSize(6)
                .anySatisfy(k -> assertThat(k).contains("badBroadExceptionMessageOnlyLogThenNull"))
                .anySatisfy(k -> assertThat(k).contains("badRuntimeExceptionMessageOnlyLogThenFalse"))
                .anySatisfy(k -> assertThat(k).contains("badThrowableMessageOnlyLogThenEmptyList"))
                .anySatisfy(k -> assertThat(k).contains("badLoggingFieldMessageOnlyLog"))
                .anySatisfy(k -> assertThat(k).contains("badLoggingAccessorMessageOnlyLog"))
                .anySatisfy(k -> assertThat(k).contains("badGetLoggingAccessorMessageOnlyLogThenNull"));
        assertThat(report.findings())
                .filteredOn(f -> f.key().contains("badBroadExceptionMessageOnlyLogThenNull"))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("logs without passing", "stack trace lost", "`null`"));
    }

    @Test
    void auditC6PureCleanupMainConsoleAndCollaboratorArgs(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "silent-exception-issues/c6-cleanup-and-args", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok").doesNotContain("Ok"))
                .noneMatch(k -> k.contains("closeResources")
                        || k.contains("cleanupState")
                        || k.contains("shutdownPool")
                        || k.contains("demo.App#main("))
                .hasSize(9)
                .anySatisfy(k -> assertThat(k).contains("badEmptyCatchMultiStmtWithCleanupInNormalMethod"))
                .anySatisfy(k -> assertThat(k).contains("closeWithoutCleanupCall"))
                .anySatisfy(k -> assertThat(k).contains("BadRunnableEmpty#run()"))
                .anySatisfy(k -> assertThat(k).contains("badScheduledEmpty"))
                .anySatisfy(k -> assertThat(k).contains("badNonReportingMutationWithResponseArg"))
                .anySatisfy(k -> assertThat(k).contains("badPlainHelperArg"))
                .anySatisfy(k -> assertThat(k).contains("badConsolePrintThenReturnInRegularMethod"))
                .anySatisfy(k -> assertThat(k).contains("BadMainEmpty#main("))
                .anySatisfy(k -> assertThat(k).contains("BadMainBareReturn#main("));
    }

    @Test
    void auditC7BenignProbesInvertedProbesAndTrailingComments(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "silent-exception-issues/c7-probes-and-comments", "silent-exception");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok").doesNotContain("Ok"))
                .hasSize(7)
                .anySatisfy(k -> assertThat(k).contains("badUnknownHostOutsideProbe"))
                .anySatisfy(k -> assertThat(k).contains("badArithmeticOutsideProbe"))
                .anySatisfy(k -> assertThat(k).contains("hasRemoteDataBad"))
                .anySatisfy(k -> assertThat(k).contains("badInvertedParseWithoutAbruptExit"))
                .anySatisfy(k -> assertThat(k).contains("badInvertedBroadExceptionWithReturn"))
                .anySatisfy(k -> assertThat(k).contains("badTrailingTodoComment"))
                .anySatisfy(k -> assertThat(k).contains("badNextLineComment"));
    }
}
