package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.exceptions.SilentExceptionRule;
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
import java.util.TreeMap;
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

    private static List<String> linesOf(Path dir, String code) throws IOException {
        return linesOf(dir, code, Map.of());
    }

    private static List<String> linesOf(Path dir, String code, Map<String, String> library) throws IOException {
        var lines = code.lines().toList();
        var files = new TreeMap<>(library);
        files.put("demo/Main.java", code);
        var found = TestModels.analyzeSingleProject(dir, files, Map.of(), false, "silent-exception")
                .findings();
        return found.stream().map(f -> lines.get(f.pos().line() - 1).strip()).toList();
    }

    /// One stray interrupt that is restored would turn the pause of the loop into none at all.
    @Test
    void issue102InterruptedInALoopThatAFlagStops(@TempDir Path dir) throws IOException {
        assertThat(linesOf(dir, """
                package demo;
                import java.util.concurrent.*;
                import java.util.concurrent.atomic.AtomicBoolean;
                public class Main {
                    private final AtomicBoolean active = new AtomicBoolean(true);
                    private volatile boolean isStopped;
                    private volatile boolean isPaused;
                    private final ExecutorService executor = Executors.newSingleThreadExecutor();
                    void start() {
                        executor.execute(() -> {
                            while (active.get()) {
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException inLoop) {
                                    System.out.println("interrupted");
                                }
                            }
                        });
                        executor.execute(this::poll);
                    }
                    private void poll() {
                        while (!isStopped) {
                            pause();
                        }
                    }
                    private void pause() {
                        try {
                            Thread.sleep(250);
                        } catch (InterruptedException calledFromLoop) {
                            System.out.println("interrupted");
                        }
                    }
                    void stop() {
                        active.set(false);
                        isStopped = true;
                        executor.shutdownNow();
                    }
                    void pauseAll() {
                        isPaused = true;
                    }
                    void otherFlag() {
                        while (isPaused) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException otherFlag) {
                                System.out.println("interrupted");
                            }
                        }
                    }
                    private volatile boolean isClosed;
                    private volatile boolean isRunning;
                    private Thread worker;
                    void close() {
                        isClosed = true;
                        worker.interrupt();
                    }
                    void onlySays() {
                        while (true) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException doesNotLeave) {
                                System.out.println("interrupted");
                            }
                            if (isClosed) {
                                System.out.println("closing");
                            }
                        }
                    }
                    void leaves() {
                        while (true) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException leaves) {
                                System.out.println("interrupted");
                            }
                            if (isClosed) {
                                break;
                            }
                        }
                    }
                    void restart() {
                        isRunning = true;
                        worker.interrupt();
                    }
                    void onlyStarted() {
                        while (isRunning) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException onlyStarted) {
                                System.out.println("interrupted");
                            }
                        }
                    }
                    void manyRounds() {
                        while (active.get()) {
                            for (int i = 0; i < 1000; i++) {
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException innerLoop) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void once() {
                        if (active.get()) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException noLoop) {
                                System.out.println("interrupted");
                            }
                        }
                    }
                    void forever() {
                        while (true) {
                            try {
                                Thread.sleep(250);
                            } catch (InterruptedException forever) {
                                System.out.println("interrupted");
                            }
                        }
                    }
                    public static void main(String[] args) {
                        var main = new Main();
                        main.start(); main.stop(); main.pauseAll(); main.otherFlag(); main.once(); main.forever(); main.close();
                        main.onlySays(); main.leaves(); main.restart(); main.onlyStarted(); main.manyRounds();
                    }
                }
                """))
                .containsExactly(
                        "} catch (InterruptedException otherFlag) {",
                        "} catch (InterruptedException doesNotLeave) {",
                        "} catch (InterruptedException onlyStarted) {",
                        "} catch (InterruptedException innerLoop) {",
                        "} catch (InterruptedException noLoop) {",
                        "} catch (InterruptedException forever) {");
    }

    /// The way back to the pause goes through the `catch` of another exception.
    @Test
    void issue107InterruptedInTheHandlerOfAStoppableLoop(@TempDir Path dir) throws IOException {
        assertThat(linesOf(dir, """
                package demo;
                import java.io.IOException;
                import java.util.concurrent.atomic.AtomicBoolean;
                public class Main {
                    private final AtomicBoolean active = new AtomicBoolean(true);
                    private Thread worker = new Thread(this::connectLoop);
                    void stop() {
                        active.set(false);
                        worker.interrupt();
                    }
                    static void connect() throws IOException {
                        throw new IOException("no connection");
                    }
                    static AutoCloseable open() throws IOException {
                        throw new IOException("no connection");
                    }
                    static void say(Exception e) {
                        System.out.println("failed: " + e);
                    }
                    void connectLoop() {
                        while (active.get()) {
                            try {
                                connect();
                            } catch (IOException e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException inHandler) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void withResources() {
                        while (active.get()) {
                            try (var connection = open()) {
                                System.out.println(connection);
                            } catch (IOException e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException behindResources) {
                                    System.out.println("interrupted");
                                }
                            } catch (Exception e) {
                                say(e);
                                pause();
                            }
                        }
                    }
                    static void pause() {
                        try {
                            Thread.sleep(250);
                        } catch (InterruptedException calledFromHandler) {
                            System.out.println("interrupted");
                        }
                    }
                    void askedInside() {
                        while (true) {
                            try {
                                if (!active.get()) {
                                    System.out.println("stopped");
                                    return;
                                }
                                Thread.sleep(250);
                            } catch (InterruptedException askedInside) {
                                System.out.println("interrupted");
                            }
                        }
                    }
                    void failsBeforeItAsks() {
                        while (true) {
                            try {
                                connect();
                                if (!active.get()) {
                                    return;
                                }
                            } catch (Exception e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException failsBefore) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void asksInWideTry() {
                        while (true) {
                            try {
                                System.out.println("next round");
                                if (!active.get()) {
                                    return;
                                }
                                connect();
                            } catch (Exception e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException wideTry) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void catchesInside() {
                        while (true) {
                            try {
                                try {
                                    connect();
                                } catch (IOException e) {
                                    say(e);
                                }
                                if (!active.get()) {
                                    connect();
                                    return;
                                }
                                connect();
                            } catch (IOException e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException caughtInside) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void sleepsInFinally() {
                        while (active.get()) {
                            try {
                                connect();
                            } catch (IOException e) {
                                say(e);
                            } finally {
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException inFinally) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void retriesWithoutAsking() {
                        while (active.get()) {
                            while (true) {
                                try {
                                    connect();
                                    break;
                                } catch (IOException e) {
                                    say(e);
                                    try {
                                        Thread.sleep(250);
                                    } catch (InterruptedException neverAsked) {
                                        System.out.println("interrupted");
                                    }
                                }
                            }
                        }
                    }
                    void catchesItsOwnEnd() {
                        while (true) {
                            try {
                                if (!active.get()) {
                                    throw new IOException("stopped");
                                }
                                connect();
                            } catch (IOException e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException neverEnds) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    void once() {
                        if (active.get()) {
                            try {
                                connect();
                            } catch (IOException e) {
                                say(e);
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException noLoop) {
                                    System.out.println("interrupted");
                                }
                            }
                        }
                    }
                    public static void main(String[] args) {
                        var main = new Main();
                        main.worker.start(); main.withResources(); main.askedInside(); main.failsBeforeItAsks();
                        main.asksInWideTry(); main.catchesInside(); main.sleepsInFinally(); main.retriesWithoutAsking();
                        main.catchesItsOwnEnd(); main.once(); main.stop();
                    }
                }
                """))
                .containsExactly(
                        "} catch (InterruptedException failsBefore) {",
                        "} catch (InterruptedException neverAsked) {",
                        "} catch (InterruptedException neverEnds) {",
                        "} catch (InterruptedException noLoop) {");
    }

    @Test
    void issue103AnExceptionThatReportsItselfIsNotSwallowed(@TempDir Path dir) throws IOException {
        assertThat(linesOf(dir, """
                package demo;
                public class Main {
                    static final class CheckException extends RuntimeException {
                        private String note = "";
                        void printError(StringBuilder out) {
                            out.append(getMessage());
                        }
                        void setNote(String note) {
                            this.note = note;
                        }
                        void addNote(String more) {
                            note = note.concat(more);
                        }
                        String note() {
                            return note;
                        }
                    }
                    static void check(String name) {
                        if (name.isEmpty()) throw new CheckException();
                    }
                    static void reports(String name, StringBuilder out) {
                        try {
                            check(name);
                        } catch (CheckException reported) {
                            reported.printError(out);
                            return;
                        }
                        out.append(name);
                    }
                    static void onlySets(String name, StringBuilder out) {
                        try {
                            check(name);
                        } catch (CheckException changed) {
                            changed.setNote("a");
                            changed.addNote("b");
                            return;
                        }
                        out.append(name);
                    }
                    static void onlyReads(String name, StringBuilder out) {
                        try {
                            check(name);
                        } catch (CheckException read) {
                            read.note();
                            return;
                        }
                        out.append(name);
                    }
                    static void suppresses(String name, StringBuilder out) {
                        try {
                            check(name);
                        } catch (CheckException suppressed) {
                            suppressed.addSuppressed(new RuntimeException());
                            return;
                        }
                        out.append(name);
                    }
                    public static void main(String[] args) {
                        var out = new StringBuilder();
                        reports("a", out); onlySets("a", out); onlyReads("a", out); suppresses("a", out);
                    }
                }
                """))
                .containsExactly(
                        "} catch (CheckException changed) {",
                        "} catch (CheckException read) {",
                        "} catch (CheckException suppressed) {");
    }

    @Test
    void issue109AWakeupThatIsRaisedAgainIsNotSwallowed(@TempDir Path dir) throws IOException {
        var main = """
                package demo;
                import org.apache.kafka.clients.consumer.*;
                import org.apache.kafka.common.errors.WakeupException;
                public class Main {
                    record State(KafkaConsumer consumer) {}
                    private final Consumer own = new KafkaConsumer();
                    private long last;
                    void parameter(Consumer consumer) {
                        try {
                            last = consumer.position();
                        } catch (WakeupException sameParameter) {
                            consumer.wakeup();
                            return;
                        }
                        last++;
                    }
                    void field() {
                        try {
                            last = own.position();
                        } catch (WakeupException sameField) {
                            own.wakeup();
                            return;
                        }
                        last++;
                    }
                    void accessor(State state) {
                        try {
                            last = state.consumer().position();
                        } catch (WakeupException sameAccessor) {
                            state.consumer().wakeup();
                            return;
                        }
                        last++;
                    }
                    long behindCall(int tries) {
                        try {
                            return read();
                        } catch (WakeupException behindCall) {
                            own.wakeup();
                            return -1;
                        }
                    }
                    private long read() {
                        return own.position();
                    }
                    void lost(Consumer consumer) {
                        try {
                            last = consumer.position();
                        } catch (WakeupException lost) {
                            return;
                        }
                        last++;
                    }
                    void other(Consumer consumer) {
                        try {
                            last = consumer.position();
                        } catch (WakeupException otherConsumer) {
                            own.wakeup();
                            return;
                        }
                        last++;
                    }
                    void two(Consumer first, Consumer second) {
                        try {
                            last = first.position() + second.position();
                        } catch (WakeupException onlyFirst) {
                            first.wakeup();
                            return;
                        }
                        last++;
                    }
                    void both(Consumer first, Consumer second) {
                        try {
                            last = first.position() + second.position();
                        } catch (WakeupException both) {
                            first.wakeup();
                            second.wakeup();
                            return;
                        }
                        last++;
                    }
                    void sometimes(Consumer consumer) {
                        try {
                            last = consumer.position();
                        } catch (WakeupException onlySometimes) {
                            if (last > 0) {
                                consumer.wakeup();
                            }
                            return;
                        }
                        last++;
                    }
                    void another(Consumer consumer) {
                        try {
                            last = consumer.position();
                        } catch (WakeupException | IllegalStateException andAnother) {
                            consumer.wakeup();
                            return;
                        }
                        last++;
                    }
                    public static void main(String[] args) {
                        var main = new Main(); var consumer = new KafkaConsumer();
                        main.parameter(consumer); main.field(); main.accessor(new State(consumer)); main.behindCall(1);
                        main.lost(consumer); main.other(consumer); main.two(consumer, new KafkaConsumer());
                        main.both(consumer, new KafkaConsumer()); main.sometimes(consumer); main.another(consumer);
                        System.out.println(main.last);
                    }
                }
                """;
        var kafka = "org/apache/kafka/clients/consumer/";

        assertThat(
                        linesOf(
                                dir,
                                main,
                                Map.of(
                                        kafka + "Consumer.java",
                                        "package org.apache.kafka.clients.consumer; public interface Consumer { long position(); void wakeup(); }",
                                        kafka + "KafkaConsumer.java",
                                        """
                                package org.apache.kafka.clients.consumer;
                                public class KafkaConsumer implements Consumer {
                                    private volatile boolean isWoken;
                                    public long position() {
                                        if (isWoken) throw new org.apache.kafka.common.errors.WakeupException();
                                        return 1;
                                    }
                                    public void wakeup() { isWoken = true; }
                                }
                                """,
                                        "org/apache/kafka/common/errors/WakeupException.java",
                                        "package org.apache.kafka.common.errors; public class WakeupException extends RuntimeException {}")))
                .containsExactly(
                        "} catch (WakeupException lost) {",
                        "} catch (WakeupException otherConsumer) {",
                        "} catch (WakeupException onlyFirst) {",
                        "} catch (WakeupException onlySometimes) {",
                        "} catch (WakeupException | IllegalStateException andAnother) {");
    }

    @Test
    void issue110AnInterruptThatEndsTheThreadIsNotLost(@TempDir Path dir) throws IOException {
        assertThat(linesOf(dir, """
                package demo;
                import java.util.concurrent.*;
                public class Main {
                    private final CompletableFuture<Void> result = new CompletableFuture<>();
                    private final CountDownLatch done = new CountDownLatch(1);
                    private final CyclicBarrier barrier = new CyclicBarrier(1);
                    private final Thread worker = new Thread(() -> {
                        try {
                            Thread.sleep(1);
                        } catch (InterruptedException inField) {
                            inField.printStackTrace();
                            result().completeExceptionally(inField);
                        }
                    }, "worker");
                    CompletableFuture<Void> result() {
                        return result;
                    }
                    void builder(Runnable work) {
                        Thread.ofVirtual().name("a").start(() -> {
                            try {
                                barrier.await();
                            } catch (InterruptedException | BrokenBarrierException inBuilder) {
                                result.completeExceptionally(inBuilder);
                                return;
                            }
                            work.run();
                            result.complete(null);
                        });
                    }
                    void withFinally() {
                        Thread.startVirtualThread(() -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException beforeFinally) {
                                result.completeExceptionally(beforeFinally);
                            } finally {
                                done.countDown();
                            }
                        });
                    }
                    void goesOn(Runnable work) {
                        new Thread(() -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException goesOn) {
                                result.completeExceptionally(goesOn);
                            }
                            work.run();
                        }).start();
                    }
                    void loops(BlockingQueue<String> queue) {
                        Thread.ofPlatform().start(() -> {
                            while (true) {
                                try {
                                    System.out.println(queue.take());
                                } catch (InterruptedException inLoop) {
                                    result.completeExceptionally(inLoop);
                                }
                            }
                        });
                    }
                    void waitsInside() {
                        Thread.ofPlatform().start(() -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException waitsInside) {
                                result.completeExceptionally(waitsInside);
                                pause();
                            }
                        });
                    }
                    static void pause() {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException inCaller) {
                            return;
                        }
                    }
                    void failsInside() {
                        Thread.ofPlatform().start(() -> {
                            try {
                                try {
                                    Thread.sleep(1);
                                } catch (InterruptedException failsInside) {
                                    result.completeExceptionally(failsInside);
                                    fail();
                                }
                            } catch (java.io.IOException e) {
                                e.printStackTrace();
                                java.util.concurrent.locks.LockSupport.park();
                            }
                        });
                    }
                    static void fail() throws java.io.IOException {
                        throw new java.io.IOException("x");
                    }
                    void tellsNobody(Runnable work) {
                        Thread.ofVirtual().start(() -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException tellsNobody) {
                                return;
                            }
                            work.run();
                        });
                    }
                    void inPool(ExecutorService pool) {
                        pool.execute(() -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException inPool) {
                                result.completeExceptionally(inPool);
                            }
                        });
                    }
                    void alsoInPool(ExecutorService pool) {
                        Runnable task = () -> {
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException alsoInPool) {
                                result.completeExceptionally(alsoInPool);
                            }
                        };
                        new Thread(task).start();
                        pool.execute(task);
                    }
                    public static void main(String[] args) {
                        var main = new Main(); var pool = Executors.newCachedThreadPool();
                        main.worker.start(); main.builder(() -> {}); main.withFinally(); main.goesOn(() -> {});
                        main.loops(new ArrayBlockingQueue<>(1)); main.waitsInside(); main.failsInside(); main.tellsNobody(() -> {});
                        main.inPool(pool); main.alsoInPool(pool);
                    }
                }
                """))
                .containsExactly(
                        "} catch (InterruptedException goesOn) {",
                        "} catch (InterruptedException inLoop) {",
                        "} catch (InterruptedException waitsInside) {",
                        "} catch (InterruptedException inCaller) {",
                        "} catch (InterruptedException failsInside) {",
                        "} catch (InterruptedException tellsNobody) {",
                        "} catch (InterruptedException inPool) {",
                        "} catch (InterruptedException alsoInPool) {");
    }
}
