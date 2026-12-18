package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static org.assertj.core.api.Assertions.*;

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
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.io.IOException;
import java.nio.file.Files;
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
        var code = """
                package demo;
                import java.util.ArrayList;
                import java.util.Collections;
                import java.util.List;
                import java.util.Optional;

                class NotFoundException extends Exception {}

                interface Replies {
                    void notFound(String name);
                }

                interface Callback {
                    void onError(String reason);
                }

                interface HttpContext {
                    HttpContext status(int code);
                    void send(String body);
                    ResponseWriter response();
                }

                interface ResponseWriter {
                    void sendNotFound(String name);
                }

                final class Metrics {
                    static void increment(String name) {}
                }

                public class App {
                    private final Replies replies;

                    App(Replies replies) {
                        this.replies = replies;
                    }

                    private void recordNotFound(String name) {}

                    private String lookup(String name) throws NotFoundException {
                        if (name == null) throw new NotFoundException();
                        return name;
                    }

                    // --- Clean cases (observable side-effecting calls before fallback return) ---

                    void okFieldCollaboratorVoidReturn(String name) {
                        try {
                            lookup(name);
                        } catch (NotFoundException e) {
                            replies.notFound(name);
                            return;
                        }
                    }

                    boolean okParamCallbackFalseReturn(String name, Callback callback) {
                        try {
                            lookup(name);
                            return true;
                        } catch (NotFoundException e) {
                            callback.onError("missing: " + name);
                            return false;
                        }
                    }

                    String okThisMethodNullReturn(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            recordNotFound(name);
                            return null;
                        }
                    }

                    List<String> okStaticCollaboratorEmptyListReturn(String name) {
                        try {
                            return List.of(lookup(name));
                        } catch (NotFoundException e) {
                            Metrics.increment("not_found");
                            return Collections.emptyList();
                        }
                    }

                    void okChainedContextCall(String name, HttpContext ctx) {
                        try {
                            lookup(name);
                        } catch (NotFoundException e) {
                            ctx.status(404).send(name);
                            return;
                        }
                    }

                    void okNestedControlFlowCall(String name, boolean notify) {
                        try {
                            lookup(name);
                        } catch (NotFoundException e) {
                            if (notify) {
                                replies.notFound(name);
                            }
                            return;
                        }
                    }

                    void okDerivedLocalCollaboratorCall(String name, HttpContext ctx) {
                        try {
                            lookup(name);
                        } catch (NotFoundException e) {
                            var writer = ctx.response();
                            writer.sendNotFound(name);
                            return;
                        }
                    }

                    // --- Flagged cases (truly silent fallback returns) ---

                    void badBareVoidReturn(String name) {
                        try {
                            lookup(name);
                        } catch (NotFoundException e) {
                            return;
                        }
                    }

                    boolean badBareFalseReturn(String name) {
                        try {
                            lookup(name);
                            return true;
                        } catch (NotFoundException e) {
                            return false;
                        }
                    }

                    List<String> badBareListOfReturn(String name) {
                        try {
                            return List.of(lookup(name));
                        } catch (NotFoundException e) {
                            return List.of();
                        }
                    }

                    List<String> badBareCollectionsEmptyListReturn(String name) {
                        try {
                            return List.of(lookup(name));
                        } catch (NotFoundException e) {
                            return Collections.emptyList();
                        }
                    }

                    Optional<String> badBareOptionalEmptyReturn(String name) {
                        try {
                            return Optional.of(lookup(name));
                        } catch (NotFoundException e) {
                            return Optional.empty();
                        }
                    }

                    String badPrintStackTraceThenNull(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            e.printStackTrace();
                            return null;
                        }
                    }

                    boolean badSystemErrThenFalse(String name) {
                        try {
                            lookup(name);
                            return true;
                        } catch (NotFoundException e) {
                            System.err.println("missing");
                            return false;
                        }
                    }

                    String badPureGetterNoOpThenNull(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            e.getMessage();
                            return null;
                        }
                    }

                    String badPureJdkFactoryNoOpThenNull(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            Collections.emptyList();
                            return null;
                        }
                    }

                    String badPureLocalContainerThenNull(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            var list = new ArrayList<String>();
                            list.add(name);
                            return null;
                        }
                    }

                    String badUnusedExceptionMessageLocalThenNull(String name) {
                        try {
                            return lookup(name);
                        } catch (NotFoundException e) {
                            var msg = e.getMessage();
                            return null;
                        }
                    }
                }
                """;

        var report = analyzeSingleProject(
                dir, Map.of("demo/App.java", code), Map.of(), false, "silent-exception"
        );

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
    void issue31InterruptedExceptionRestoringInterruptFlagIsNotFlaggedOnAnyExit(@TempDir Path dir)
            throws IOException {
        var code = """
                package demo;

                interface Replies {
                    void interrupted();
                }

                public class App {
                    private final Replies replies;

                    App(Replies replies) {
                        this.replies = replies;
                    }

                    void okRestoreAndReturnVoid() {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }

                    boolean okRestoreAndReturnFalse() {
                        try {
                            Thread.sleep(10);
                            return true;
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }

                    String okRestoreAndReturnNull() {
                        try {
                            Thread.sleep(10);
                            return "ok";
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return null;
                        }
                    }

                    void okRestoreAndBreak() {
                        for (var i = 0; i < 3; i++) {
                            try {
                                Thread.sleep(10);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }

                    void okRestoreAndContinue() {
                        for (var i = 0; i < 3; i++) {
                            try {
                                Thread.sleep(10);
                            } catch (InterruptedException e) {
                                java.lang.Thread.currentThread().interrupt();
                                continue;
                            }
                        }
                    }

                    void badReturnVoidWithoutInterrupt() {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }

                    boolean badReturnFalseWithoutInterrupt() {
                        try {
                            Thread.sleep(10);
                            return true;
                        } catch (InterruptedException e) {
                            return false;
                        }
                    }

                    void badCollaboratorWithoutInterrupt() {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            replies.interrupted();
                            return;
                        }
                    }
                }
                """;

        var report = analyzeSingleProject(
                dir, Map.of("demo/App.java", code), Map.of(), false, "silent-exception"
        );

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
    void issue32UnnamedCatchVariableInJavacAstIsIgnoredExceptInterrupted(@TempDir Path dir)
            throws IOException {
        var code = """
                package demo;
                public class App {
                    static void okUnnamedEmpty(String s) {
                        try {
                            Integer.parseInt(s);
                        } catch (IllegalArgumentException _) {
                        }
                    }

                    static String okUnnamedFallback(String s) {
                        try {
                            return String.valueOf(Integer.parseInt(s));
                        } catch (IllegalArgumentException _) {
                            return null;
                        }
                    }

                    static void okUnnamedInterruptedRestored() {
                        try {
                            Thread.sleep(1);
                        } catch (InterruptedException _) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }

                    static void badUnnamedInterruptedDropped() {
                        try {
                            Thread.sleep(1);
                        } catch (InterruptedException _) {
                        }
                    }
                }
                """;

        var mainSrc = dir.resolve("src/main/java");
        var file = mainSrc.resolve("demo/App.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, code);

        var feature = Runtime.version().feature();
        var release = Math.max(feature, 21);
        var relStr = Integer.toString(release);
        var compilerArgs = feature >= 22 ? List.<String>of() : List.of("--enable-preview");

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main",
                false, false, List.of(mainSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), release, relStr, relStr, "UTF-8", compilerArgs
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                model, Configuration.EMPTY, new TreeSet<>(Set.of("silent-exception")), null, Map.of(), Set.of()
        ).report();

        assertThat(report.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.key()).contains("badUnnamedInterruptedDropped");
                    assertThat(f.message())
                            .contains("`catch (java.lang.InterruptedException _)`")
                            .doesNotContain("java.lang.InterruptedException )");
                });
    }

    @Test
    void issue32EmptyVarNameInCatchFactIsTreatedAsUnnamedAndFormattedAsUnderscore() {
        var file = "src/main/java/demo/App.java";
        var ignoredEmpty = new CatchFact(
                "demo.App#ok()", new Pos(file, 0, 10, 5, 1, 5, 11),
                List.of("java.lang.IllegalArgumentException"), "",
                true, false, false, false, false, false,
                false, null, false, false, false,
                null, null, false, false, false, false, false
        );
        var droppedInterrupt = new CatchFact(
                "demo.App#bad()", new Pos(file, 20, 30, 10, 1, 10, 11),
                List.of("java.lang.InterruptedException"), "",
                true, false, false, false, false, false,
                false, null, false, false, true,
                null, null, false, false, false, false, false
        );
        var unit = new UnitFacts(
                ":/main", ":", "main", false, false,
                List.of(), List.of(), List.of(), false, 22, false, Set.of(), Set.of(),
                List.of(new FileFact(file, "demo", 20, false, false, List.of(), List.of())),
                List.of(), List.of(), List.of(),
                List.of(ignoredEmpty, droppedInterrupt),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of()
        );
        var emptyRefs = new ExternalRefs(
                Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
                Map.of(), false, Map.of()
        );
        var program = Program.build(
                new ProgramFacts(List.of(unit), Set.of(), List.of(), List.of(), emptyRefs, List.of()),
                Config.resolveModels(Path.of("."), Configuration.EMPTY)
        );

        var findings = SilentExceptionRule.check(program, Rules.require("silent-exception"));
        assertThat(findings)
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.key()).contains("demo.App#bad()");
                    assertThat(f.message())
                            .contains("`catch (java.lang.InterruptedException _)`")
                            .doesNotContain("java.lang.InterruptedException )");
                });
    }

    @Test
    void issue46NonReportingStateMutationBeforeReturnIsFlaggedWhileReportingCollaboratorsStaySilent(@TempDir Path dir)
            throws IOException {
        var code = """
                package demo;
                import java.util.ArrayList;
                import java.util.HashMap;
                import java.util.List;
                import java.util.Map;

                interface Reporter {
                    void report(String message);
                    void reportError(String message);
                    void clear();
                }

                interface Sender {
                    void sendMessage(String message);
                }

                interface CustomSink {
                    void handle(Throwable t);
                    void handleMessage(String message);
                }

                final class State {
                    void reset() {}
                    void markStale() {}
                }

                final class Conn {
                    void close() {}
                }

                public class Parser {
                    private final Reporter reporter;
                    private final Sender sender;
                    private final CustomSink sink;
                    private final Map<String, Integer> cache = new HashMap<>();
                    private final List<String> items = new ArrayList<>();
                    private final State state = new State();
                    private final Conn conn = new Conn();

                    Parser(Reporter reporter, Sender sender, CustomSink sink) {
                        this.reporter = reporter;
                        this.sender = sender;
                        this.sink = sink;
                    }

                    // --- Clean cases (error-reporting / messaging / exception-propagating calls) ---

                    void okReportsToUser(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.reporter.report("not a number: " + text);
                            return;
                        }
                    }

                    void okReportsWithExceptionMessage(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.reporter.reportError("failed: " + e.getMessage());
                            return;
                        }
                    }

                    void okSendMessage(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.sender.sendMessage("invalid: " + text);
                            return;
                        }
                    }

                    void okPassesExceptionToCustomSink(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.sink.handle(e);
                            return;
                        }
                    }

                    void okPassesDerivedExceptionMessageToHelper(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            var msg = e.getMessage();
                            this.sink.handleMessage(msg);
                            return;
                        }
                    }

                    // --- Flagged cases (cleanup / state-mutation calls that drop the failure) ---

                    void badClearsCacheMap(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.cache.clear();
                            return;
                        }
                    }

                    void badResetsState(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.state.reset();
                            return;
                        }
                    }

                    void badClosesConnection(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.conn.close();
                            return;
                        }
                    }

                    void badRemovesFromList(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.items.remove(text);
                            return;
                        }
                    }

                    void badClearsEvenOnReporter(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.reporter.clear();
                            return;
                        }
                    }

                    void badUnrelatedHelperMutation(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            this.state.markStale();
                            return;
                        }
                    }

                    void badPlainReturn(String text) {
                        try {
                            cache.put(text, Integer.parseInt(text));
                        } catch (Exception e) {
                            return;
                        }
                    }

                    String badLocalContainerWithExceptionMessage(String text) {
                        try {
                            return String.valueOf(Integer.parseInt(text));
                        } catch (Exception e) {
                            var list = new ArrayList<String>();
                            list.add(e.getMessage());
                            return null;
                        }
                    }
                }
                """;

        var report = analyzeSingleProject(
                dir, Map.of("demo/Parser.java", code), Map.of(), false, "silent-exception"
        );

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
        var code = """
                package demo;
                import java.util.concurrent.CompletableFuture;
                import java.util.concurrent.ExecutorService;
                import java.util.function.Consumer;
                import java.util.logging.Logger;

                public final class App {
                    private final Logger logger = Logger.getLogger("demo");

                    @FunctionalInterface
                    private interface Step {
                        void handle() throws Exception;
                    }

                    // --- Flagged cases ---

                    void badDirect(String input) {
                        try {
                            parse(input);
                        } catch (Exception exception) {
                            this.logger.warning("direct failed: " + exception.getMessage());
                        }
                    }

                    void badConsumerLambda(String input) {
                        later(input, value -> {
                            try {
                                parse(value);
                            } catch (Exception exception) {
                                this.logger.warning("lambda failed: " + exception.getMessage());
                            }
                        });
                    }

                    void badResponseCallbackLambda(String input) {
                        CompletableFuture.completedFuture(input).thenAccept(resp -> {
                            try {
                                parse(resp);
                            } catch (Exception exception) {
                                this.logger.warning("resp failed: " + exception.getMessage());
                            }
                        });
                    }

                    private void run(Step step) {
                        try {
                            step.handle();
                        } catch (Exception exception) {
                            this.logger.warning("run failed: " + exception.getMessage());
                        }
                    }

                    private void run() {
                        try {
                            parse("");
                        } catch (Exception exception) {
                            this.logger.warning("zero-arg run failed: " + exception.getMessage());
                        }
                    }

                    private void badAttempt(Step step) {
                        try {
                            step.handle();
                        } catch (Exception exception) {
                            this.logger.warning("attempt failed: " + exception.getMessage());
                        }
                    }

                    public static void main(String[] args) {
                        var app = new App();
                        later(args[0], value -> {
                            try {
                                parse(value);
                            } catch (Exception exception) {
                                app.logger.warning("main callback failed: " + exception.getMessage());
                            }
                        });
                    }

                    // --- Clean cases (true boundary entry points) ---

                    final class OkRunnableWorker implements Runnable {
                        @Override
                        public void run() {
                            try {
                                parse("x");
                            } catch (Exception exception) {
                                logger.warning("worker failed: " + exception.getMessage());
                            }
                        }
                    }

                    final class OkThreadWorker extends Thread {
                        @Override
                        public void run() {
                            try {
                                parse("x");
                            } catch (Exception exception) {
                                logger.warning("thread failed: " + exception.getMessage());
                            }
                        }
                    }

                    void okExecutorLambda(ExecutorService executor, String input) {
                        executor.execute(() -> {
                            try {
                                parse(input);
                            } catch (Exception exception) {
                                this.logger.warning("executor failed: " + exception.getMessage());
                            }
                        });
                    }

                    void okThreadLambda(String input) {
                        new Thread(() -> {
                            try {
                                parse(input);
                            } catch (Exception exception) {
                                this.logger.warning("thread lambda failed: " + exception.getMessage());
                            }
                        }).start();
                    }

                    void okRunAsyncLambda(String input) {
                        CompletableFuture.runAsync(() -> {
                            try {
                                parse(input);
                            } catch (Exception exception) {
                                this.logger.warning("async failed: " + exception.getMessage());
                            }
                        });
                    }

                    private static void later(String input, Consumer<String> callback) {
                        callback.accept(input);
                    }

                    private static void parse(String input) throws Exception {
                        if (input.isBlank()) {
                            throw new Exception("blank");
                        }
                    }
                }
                """;

        var report = analyzeSingleProject(
                dir, Map.of("demo/App.java", code), Map.of(), false, "silent-exception"
        );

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
    void issue53CompletableFutureCompletedFutureAndStageFallbacksAreReported(@TempDir Path dir)
            throws IOException {
        var code = """
                package demo;
                import static java.util.concurrent.CompletableFuture.completedFuture;

                import java.util.List;
                import java.util.Optional;
                import java.util.concurrent.CompletableFuture;
                import java.util.concurrent.CompletionStage;
                import java.util.logging.Level;
                import java.util.logging.Logger;

                interface Remote {
                    boolean lookup(String key);
                }

                interface Reporter {
                    void report(String message);
                }

                public class Client {
                    private final Remote remote;
                    private final Reporter reporter;
                    private final Logger logger = Logger.getLogger("demo");

                    Client(Remote remote, Reporter reporter) {
                        this.remote = remote;
                        this.reporter = reporter;
                    }

                    // --- Flagged cases ---

                    CompletableFuture<Boolean> badPrintThenCompletedFalse(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            e.printStackTrace();
                            return CompletableFuture.completedFuture(false);
                        }
                    }

                    CompletableFuture<Boolean> badSilentCompletedFalse(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture(false);
                        }
                    }

                    CompletableFuture<String> badSilentCompletedNull(String key) {
                        try {
                            return CompletableFuture.completedFuture(String.valueOf(this.remote.lookup(key)));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture(null);
                        }
                    }

                    CompletableFuture<List<String>> badSilentCompletedEmptyList(String key) {
                        try {
                            return CompletableFuture.completedFuture(List.of(String.valueOf(this.remote.lookup(key))));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture(List.of());
                        }
                    }

                    CompletableFuture<Optional<String>> badSilentCompletedOptionalEmpty(String key) {
                        try {
                            return CompletableFuture.completedFuture(Optional.of(String.valueOf(this.remote.lookup(key))));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture(Optional.empty());
                        }
                    }

                    CompletionStage<Boolean> badSilentCompletedStageFalse(String key) {
                        try {
                            return CompletableFuture.completedStage(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedStage(false);
                        }
                    }

                    CompletionStage<String> badPrintThenCompletedStageNull(String key) {
                        try {
                            return CompletableFuture.completedStage(String.valueOf(this.remote.lookup(key)));
                        } catch (RuntimeException e) {
                            e.printStackTrace();
                            return CompletableFuture.completedStage(null);
                        }
                    }

                    CompletableFuture<Integer> badStaticImportCompletedFutureZero(String key) {
                        try {
                            return completedFuture(this.remote.lookup(key) ? 1 : 0);
                        } catch (RuntimeException e) {
                            return completedFuture(0);
                        }
                    }

                    // --- Clean cases ---

                    CompletableFuture<Boolean> okLoggedCompletedFalse(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            logger.log(Level.WARNING, "lookup failed", e);
                            return CompletableFuture.completedFuture(false);
                        }
                    }

                    CompletableFuture<Boolean> okReportedCompletedFalse(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            reporter.report("lookup failed: " + key);
                            return CompletableFuture.completedFuture(false);
                        }
                    }

                    CompletableFuture<Boolean> okFailedFuture(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            return CompletableFuture.failedFuture(e);
                        }
                    }

                    CompletableFuture<Boolean> okCompletedNonFallbackTrue(String key) {
                        try {
                            return CompletableFuture.completedFuture(this.remote.lookup(key));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture(true);
                        }
                    }

                    CompletableFuture<String> okCompletedNonFallbackString(String key) {
                        try {
                            return CompletableFuture.completedFuture(String.valueOf(this.remote.lookup(key)));
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedFuture("fallback-status");
                        }
                    }
                }
                """;

        var report = analyzeSingleProject(
                dir, Map.of("demo/Client.java", code), Map.of(), false, "silent-exception"
        );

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
}
