package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class UnprotectedScheduleRuleTest {
    private static final String STORE = """
            package demo;
            import java.io.*;
            import java.nio.file.*;
            class Store implements Runnable {
                void clean() {
                    try {
                        Files.delete(Path.of("old"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                void cleanQuietly() {
                    try {
                        clean();
                    } catch (RuntimeException e) {
                        System.err.println(e);
                    }
                }
                void parse() { Integer.parseInt("1"); }
                @Override public void run() { clean(); }
            }
            """;

    private static List<Finding.Item> check(Path dir, String statement) throws IOException {
        var main = """
                package demo;
                import java.util.*;
                import java.util.concurrent.*;
                public final class Main {
                    static final ScheduledExecutorService POOL = Executors.newScheduledThreadPool(1);
                    static final Store STORE = new Store();
                    static void every(Runnable task) { POOL.scheduleAtFixedRate(task, 0, 1, TimeUnit.HOURS); }
                    static void guarded(Runnable task) {
                        POOL.scheduleAtFixedRate(() -> {
                            try { task.run(); } catch (RuntimeException e) { System.err.println(e); }
                        }, 0, 1, TimeUnit.HOURS);
                    }
                    public static void main(String[] args) {
                        %s
                    }
                }
                """.formatted(statement);
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/Store.java", STORE, "demo/Main.java", main),
                        Map.of(),
                        false,
                        "unprotected-schedule")
                .findings();
    }

    @Test
    void followsTheExceptionThroughTheProgram(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "POOL.scheduleWithFixedDelay(() -> STORE.clean(), 0, 1, TimeUnit.HOURS);"))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.message()).isEqualTo("one `UncheckedIOException` stops this periodic task for good");
                    assertThat(f.evidence())
                            .containsExactly(
                                    "`scheduleWithFixedDelay` never runs a task again once it has thrown, and says nothing",
                                    "`Main.main` calls `Store.clean` (src/main/java/demo/Main.java:14:43)",
                                    "`Store.clean` throws `UncheckedIOException` (src/main/java/demo/Store.java:9:13)");
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "POOL.scheduleAtFixedRate(STORE::clean, 0, 1, TimeUnit.HOURS);",
                "POOL.scheduleAtFixedRate(STORE, 0, 1, TimeUnit.HOURS);",
                "POOL.scheduleAtFixedRate(new Store(), 0, 1, TimeUnit.HOURS);",
                "Runnable task = () -> List.of(1, 2).forEach(i -> STORE.clean()); POOL.scheduleAtFixedRate(task, 0, 1, TimeUnit.HOURS);",
                "every(STORE::clean);",
                "new Timer().schedule(new TimerTask() { public void run() { STORE.clean(); } }, 0, 1000);",
            })
    void seesTheTaskHoweverItIsPassed(String statement, @TempDir Path dir) throws IOException {
        assertThat(check(dir, statement)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "POOL.scheduleAtFixedRate(STORE::cleanQuietly, 0, 1, TimeUnit.HOURS);",
                "POOL.scheduleAtFixedRate(STORE::parse, 0, 1, TimeUnit.HOURS);",
                "POOL.schedule(STORE::clean, 1, TimeUnit.HOURS);",
                "guarded(STORE::clean);",
                "POOL.scheduleAtFixedRate(() -> { try { STORE.clean(); } finally { System.gc(); } }, 0, 1, TimeUnit.HOURS); // jakiri-ignore[unprotected-schedule]: a test",
            })
    void staysSilent(String statement, @TempDir Path dir) throws IOException {
        assertThat(check(dir, statement)).isEmpty();
    }
}
