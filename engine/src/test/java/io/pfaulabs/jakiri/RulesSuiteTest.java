package io.pfaulabs.jakiri;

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
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Positive and silence-guard tests covering jakiri rules against real javac analysis.
 */
final class RulesSuiteTest {

    @Test
    void unwiredCodeReportsDeadClusterAndHonorsJpmsAndGuards(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir.resolve("cluster"),
                Map.of(
                        "demo/Main.java", """
                        package demo;
                        import java.io.Serializable;
                        public class Main implements Serializable {
                            private static final long serialVersionUID = 1L;
                            private Main() {}
                            public static void main(String[] args) {
                                Live.go();
                                Mode.values();
                            }
                            @SuppressWarnings("unused")
                            static void keptBySuppress() {}
                        }
                        """,
                        "demo/Mode.java", "package demo; enum Mode { FAST, SLOW }",
                        "demo/Live.java", "package demo; class Live { static void go() {} }",
                        "demo/DeadA.java", "package demo; class DeadA { static void a() { DeadB.b(); } }",
                        "demo/DeadB.java", "package demo; class DeadB { static void b() { DeadA.a(); } }"),
                Map.of(),
                false,
                "unwired-code");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactlyInAnyOrder("demo.DeadA", "demo.DeadB");

        // Published library with JPMS module-info: exported public class stays live, unexported public class is
        // flagged!
        var jpms = analyzeSingleProject(
                dir.resolve("jpms"),
                Map.of(
                        "module-info.java",
                        "module demo.lib { exports demo.api; }",
                        "demo/api/PublicApi.java",
                        "package demo.api; public class PublicApi { public void call() {} }",
                        "demo/internal/HiddenDead.java",
                        "package demo.internal; public class HiddenDead { public void nope() {} }"),
                Map.of(),
                true,
                "unwired-code");

        assertThat(jpms.findings()).extracting(Finding.Item::key).containsExactly("demo.internal.HiddenDead");
    }

    @Test
    void singleImplAbstractionSilenceGuards(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of("demo/Func.java", """
                        package demo;
                        @FunctionalInterface
                        interface Func { int apply(int x); }
                        class FuncImpl implements Func { public int apply(int x) { return x + 1; } }
                        class App {
                            public static void main(String[] args) {
                                Func f = new FuncImpl();
                                f.apply(1);
                            }
                        }
                        """), Map.of(), false, "single-impl-abstraction");
        assertThat(r.findings()).isEmpty();

        // Published library interface stays silent
        var lib = analyzeSingleProject(
                dir.resolve("lib"),
                Map.of(
                        "demo/Api.java",
                        "package demo; public interface Api { void a(); void b(); }",
                        "demo/ApiImpl.java",
                        "package demo; class ApiImpl implements Api { public void a() {} public void b() {} }"),
                Map.of(),
                true,
                "single-impl-abstraction");
        assertThat(lib.findings()).isEmpty();
    }

    @Test
    void passThroughSilenceGuardsForOverrideVisibilityJdkDomainAndMethodRef(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of("demo/App.java", """
                        package demo;
                        import java.util.function.Function;
                        interface Base { String run(String s); }
                        public class App implements Base {
                            private final String text = "";
                            @Override
                            public String run(String s) { return helper(s); }
                            public String exposed(String s) { return helper(s); }
                            private String helper(String s) { return s.trim(); }
                            boolean isBlankAlias() { return text.isEmpty(); }
                            static String viaRef(String s) { return target(s); }
                            static String target(String s) { return s + "!"; }
                            public static void main(String[] args) {
                                var a = new App();
                                a.run("x");
                                a.exposed("y");
                                a.isBlankAlias();
                                Function<String, String> fn = App::viaRef;
                                fn.apply("z");
                            }
                        }
                        """), Map.of(), false, "pass-through");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void silentExceptionAndCauseErasureGuards(@TempDir Path dir) throws IOException {
        var code = """
                package demo;
                import java.io.IOException;
                public class App {
                    static void cases(int mode) {
                        try { throw new IOException("a"); } catch (IOException ignored) {}
                        try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                        try { throw new IOException("b"); } catch (IOException e) { System.err.println(e); }
                        if (mode == 1) {
                            try { throw new IllegalArgumentException("c"); } catch (IllegalArgumentException e) { throw new RuntimeException(e); }
                        } else {
                            try { throw new IOException("d"); } catch (IOException e) {
                                var ex = new IllegalStateException("wrapped");
                                ex.initCause(e);
                                throw ex;
                            }
                        }
                    }
                    public static void main(String[] args) { cases(args.length); }
                }
                """;
        var silent = analyzeSingleProject(
                dir.resolve("s"), Map.of("demo/App.java", code), Map.of(), false, "silent-exception");
        assertThat(silent.findings())
                .hasSize(2); // InterruptedException ignored + log-and-swallow; IOException ignored stays silent

        var erased = analyzeSingleProject(
                dir.resolve("e"), Map.of("demo/App.java", code), Map.of(), false, "exception-cause-erasure");
        assertThat(erased.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("needlessly wraps unchecked"));
    }

    @Test
    void timeInTestRespectsInjectedClock(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of("demo/App.java", "package demo; public class App { public static void main(String[] args) {} }"),
                Map.of("demo/ClockTest.java", """
                        package demo;
                        import java.time.Clock;
                        import java.time.Instant;
                        public class ClockTest {
                            void testWithClock(Clock clock) {
                                var t = Instant.now(clock);
                                System.out.println(t);
                            }
                        }
                        """),
                false,
                "time-in-test");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void singleImplAbstractionReportsAndRespectsSecondImpl(@TempDir Path dir) throws IOException {
        var single = analyzeSingleProject(
                dir.resolve("single"), Map.of("demo/Service.java", """
                        package demo;
                        interface Service { void run(); int count(); }
                        class ServiceImpl implements Service {
                            public void run() {}
                            public int count() { return 1; }
                        }
                        class App {
                            public static void main(String[] args) {
                                Service s = new ServiceImpl();
                                s.run();
                                s.count();
                            }
                        }
                        """), Map.of(), false, "single-impl-abstraction");
        assertThat(single.findings()).hasSize(1);

        var dual = analyzeSingleProject(
                dir.resolve("dual"), Map.of("demo/Service.java", """
                        package demo;
                        interface Service { void run(); int count(); }
                        class ImplA implements Service {
                            public void run() {}
                            public int count() { return 1; }
                        }
                        class ImplB implements Service {
                            public void run() {}
                            public int count() { return 2; }
                        }
                        class App {
                            public static void main(String[] args) {
                                Service s = args.length > 0 ? new ImplA() : new ImplB();
                                s.run();
                            }
                        }
                        """), Map.of(), false, "single-impl-abstraction");
        assertThat(dual.findings()).isEmpty();
    }

    @Test
    void passThroughReportsHollowWrapperAndSkipsSynchronized(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of("demo/App.java", """
                        package demo;
                        class Repo { String find(int id) { return "x" + id; } }
                        public class App {
                            private final Repo repo = new Repo();
                            String find(int id) { return repo.find(id); }
                            synchronized String findSync(int id) { return repo.find(id); }
                            public static void main(String[] args) {
                                var a = new App();
                                a.find(1);
                                a.findSync(2);
                            }
                        }
                        """), Map.of(), false, "pass-through");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("#find("));
    }

    @Test
    void passThroughSkipsEncapsulatedPrivateFieldQueryCalledExternally(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Tally.java", """
                        package demo;
                        import java.util.HashMap;
                        import java.util.Map;
                        final class Tally {
                            private final Map<String, Integer> counts = new HashMap<>();
                            void add(String key) { counts.merge(key, 1, Integer::sum); }
                            boolean isEmpty() { return counts.isEmpty(); }
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public final class Main {
                            public static void main(String[] args) {
                                var tally = new Tally();
                                for (var arg : args) tally.add(arg);
                                System.out.println(tally.isEmpty());
                            }
                        }
                        """),
                Map.of(),
                false,
                "pass-through");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void auditRegressionsDateClockBlockingSubtypesUnbracedIfAndTodoIdentifier(@TempDir Path dir) throws IOException {
        // 1. new Date(), Calendar.getInstance(), Clock.systemUTC() in test assertions; Thread.sleep(Duration.ZERO)
        // ignored
        var timeReport = analyzeSingleProject(
                dir.resolve("time"),
                Map.of("demo/App.java", "package demo; public class App { public static void main(String[] args) {} }"),
                Map.of("demo/ClockTest.java", """
                                package demo;
                                import java.time.Clock;
                                import java.time.Duration;
                                import java.util.Calendar;
                                import java.util.Date;
                                class ClockTest {
                                    void testLegacyClocks() throws Exception {
                                        Thread.sleep(Duration.ZERO);
                                        assert new Date().getTime() > 0;
                                        assert Calendar.getInstance().getTimeInMillis() > 0;
                                        assert Clock.systemUTC().millis() > 0;
                                    }
                                }
                                """),
                false,
                "time-in-test");
        assertThat(timeReport.findings())
                .extracting(f -> f.message())
                .anyMatch(m -> m.contains("java.util.Date.<init>"))
                .anyMatch(m -> m.contains("java.util.Calendar.getInstance"))
                .anyMatch(m -> m.contains("java.time.Clock.systemUTC"))
                .noneMatch(m -> m.contains("Thread.sleep"));

        // 2. BlockingQueue concrete subtype take() caught; Thread.ofVirtual().start(...) allowed
        var asyncReport = analyzeSingleProject(
                dir.resolve("async"), Map.of("demo/AsyncApp.java", """
                        package demo;
                        import java.util.concurrent.CompletableFuture;
                        import java.util.concurrent.LinkedBlockingQueue;
                        public class AsyncApp {
                            private static final LinkedBlockingQueue<String> Q = new LinkedBlockingQueue<>();
                            public static void main(String[] args) {
                                CompletableFuture.runAsync(() -> {
                                    try { Q.take(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                });
                                Thread.ofVirtual().start(() -> {
                                    try { Q.take(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                });
                            }
                        }
                        """), Map.of(), false, "blocking-in-async");
        assertThat(asyncReport.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("take"));

        // 3. Unbraced if write-only field does NOT attach unsafe DeleteWriteOnly autofix
        var writeOnly = analyzeSingleProject(
                dir.resolve("unbraced"), Map.of("demo/Guard.java", """
                        package demo;
                        public class Guard {
                            private int dead;
                            void run(boolean cond) {
                                if (cond)
                                    this.dead = 1;
                                System.out.println("work");
                            }
                            public static void main(String[] args) { new Guard().run(args.length > 0); }
                        }
                        """), Map.of(), false, "write-only-state");
        assertThat(writeOnly.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.autofix()).isNull());

        // 4. List<Todo> getTodos() is NOT flagged as fake-implementation
        var fakeReport = analyzeSingleProject(
                dir.resolve("todo"), Map.of("demo/TodoService.java", """
                        package demo;
                        import java.util.List;
                        record Todo(String title) {}
                        public class TodoService {
                            List<Todo> getTodos() { return List.of(); }
                            public static void main(String[] args) { System.out.println(new TodoService().getTodos()); }
                        }
                        """), Map.of(), false, "fake-implementation");
        assertThat(fakeReport.findings()).isEmpty();
    }

    @Test
    void overwideContractReportsNullableAndOptional(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Nullable.java", "package demo; public @interface Nullable {}",
                        "demo/App.java", """
                        package demo;
                        import java.util.Optional;
                        public class App {
                            static String greet(@Nullable String name) {
                                return name == null ? "anon" : name;
                            }
                            static Optional<String> alwaysPresent(String s) {
                                return Optional.of(s);
                            }
                            static Optional<String> maybeEmpty(String s) {
                                return s.isEmpty() ? Optional.empty() : Optional.of(s);
                            }
                            public static void main(String[] args) {
                                greet("alice");
                                alwaysPresent("x");
                                maybeEmpty("y");
                            }
                        }
                        """),
                Map.of(),
                false,
                "overwide-contract");

        assertThat(r.findings())
                .hasSize(2)
                .anySatisfy(f -> assertThat(f.key()).contains("param:name"))
                .anySatisfy(f -> assertThat(f.key()).contains("alwaysPresent").endsWith("#return"));
    }

    @Test
    void writeOnlyStateReportsAndSkipsAliasedParameterCollection(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of("demo/App.java", """
                        package demo;
                        import java.util.ArrayList;
                        import java.util.List;
                        public class App {
                            private final List<String> deadLog = new ArrayList<>();
                            private final List<String> externalSink;
                            App(List<String> sink) { this.externalSink = sink; }
                            void run() {
                                deadLog.add("ignored");
                                externalSink.add("observed");
                            }
                            public static void main(String[] args) {
                                var out = new ArrayList<String>();
                                new App(out).run();
                                System.out.println(out.size());
                            }
                        }
                        """), Map.of(), false, "write-only-state");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.App#deadLog");
    }

    @Test
    void inertConfigFieldReportsUnusedValueField(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "org/springframework/beans/factory/annotation/Value.java",
                        "package org.springframework.beans.factory.annotation; public @interface Value { String value(); }",
                        "demo/App.java",
                        """
                        package demo;
                        import org.springframework.beans.factory.annotation.Value;
                        public class App {
                            @Value("${app.dead}")
                            private String deadKnob;
                            @Value("${app.live}")
                            private String liveKnob;
                            public static void main(String[] args) {
                                System.out.println(new App().liveKnob);
                            }
                        }
                        """),
                Map.of(),
                false,
                "inert-config-field");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.App#deadKnob");
    }

    @Test
    void silentExceptionAndCauseErasure(@TempDir Path dir) throws IOException {
        var code = """
                package demo;
                import java.io.IOException;
                public class App {
                    static void bad() {
                        try {
                            Thread.sleep(1);
                        } catch (InterruptedException e) {
                            System.err.println(e);
                        }
                        try {
                            throw new IOException("disk");
                        } catch (IOException e) {
                            throw new IllegalStateException("failed: " + e.getMessage());
                        }
                    }
                    static Integer tryParse(String s) {
                        try {
                            return Integer.parseInt(s);
                        } catch (NumberFormatException e) {
                            return null;
                        }
                    }
                    public static void main(String[] args) {
                        bad();
                        tryParse("123");
                    }
                }
                """;
        var silent = analyzeSingleProject(
                dir.resolve("s"), Map.of("demo/App.java", code), Map.of(), false, "silent-exception");
        assertThat(silent.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("interrupt"));

        var erased = analyzeSingleProject(
                dir.resolve("e"), Map.of("demo/App.java", code), Map.of(), false, "exception-cause-erasure");
        assertThat(erased.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("erases the stack trace"));
    }

    @Test
    void blockingInAsyncReportsCommonPoolAndSkipsVirtualThread(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of("demo/App.java", """
                        package demo;
                        import java.util.concurrent.CompletableFuture;
                        public class App {
                            public static void main(String[] args) {
                                CompletableFuture.runAsync(() -> {
                                    try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                });
                                Thread.startVirtualThread(() -> {
                                    try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                });
                            }
                        }
                        """), Map.of(), false, "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Thread.sleep"));
    }

    @Test
    void timeInTestReportsSleepAndAssertionClockWhileSkippingFixtureAndPollingLoop(@TempDir Path dir)
            throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of("demo/App.java", "package demo; public class App { public static void main(String[] args) {} }"),
                Map.of("demo/AppTest.java", """
                        package demo;
                        import java.time.Instant;
                        public class AppTest {
                            static void assertTrue(boolean ok) { if (!ok) throw new AssertionError(); }
                            void testFlaky(Instant expires, boolean ready) throws Exception {
                                Thread.sleep(5);
                                assertTrue(expires.isAfter(Instant.now()));
                                // Fixture timestamp outside assertion -> silent
                                var createdAt = Instant.now();
                                System.out.println(createdAt);
                                // Polling loop sleep -> silent
                                while (!ready) {
                                    Thread.sleep(5);
                                }
                                // Background worker simulating slow work -> silent
                                new Thread(() -> {
                                    try { Thread.sleep(5); } catch (InterruptedException ignored) {}
                                });
                            }
                        }
                        """),
                false,
                "time-in-test");
        assertThat(r.findings())
                .hasSize(2)
                .extracting(Finding.Item::message)
                .anyMatch(m -> m.contains("Thread.sleep"))
                .anyMatch(m -> m.contains("Instant.now"));
    }

    @Test
    void architectureRulesPackageCycleLongFileWideDirectory(@TempDir Path dir) throws IOException {
        var cycle = analyzeSingleProject(
                dir.resolve("cycle"),
                Map.of(
                        "demo/a/A.java", "package demo.a; import demo.b.B; public class A { B b; }",
                        "demo/b/B.java", "package demo.b; import demo.a.A; public class B { A a; }"),
                Map.of(),
                false,
                "package-cycle");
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
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "reactor/core/scheduler/Scheduler.java",
                        "package reactor.core.scheduler; public interface Scheduler {}",
                        "reactor/core/scheduler/Schedulers.java",
                        """
                        package reactor.core.scheduler;
                        public final class Schedulers {
                            public static Scheduler boundedElastic() { return new Scheduler() {}; }
                        }
                        """,
                        "reactor/core/publisher/Mono.java",
                        """
                        package reactor.core.publisher;
                        import java.util.concurrent.Callable;
                        import reactor.core.scheduler.Scheduler;
                        public final class Mono<T> {
                            public static <T> Mono<T> fromCallable(Callable<T> c) { return new Mono<>(); }
                            public Mono<T> subscribeOn(Scheduler s) { return this; }
                        }
                        """,
                        "demo/Feed.java",
                        """
                        package demo;
                        import java.nio.file.Files;
                        import java.nio.file.Path;
                        import reactor.core.publisher.Mono;
                        import reactor.core.scheduler.Schedulers;
                        public class Feed {
                            Mono<String> bad(Path p) {
                                return Mono.fromCallable(() -> Files.readString(p));
                            }
                            Mono<String> good(Path p) {
                                return Mono.fromCallable(() -> Files.readString(p))
                                        .subscribeOn(Schedulers.boundedElastic());
                            }
                            public static void main(String[] args) {
                                var f = new Feed();
                                f.bad(Path.of("a"));
                                f.good(Path.of("b"));
                            }
                        }
                        """),
                Map.of(),
                false,
                "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Files.readString", "reactor"));
    }

    @Test
    void singleImplAbstractionStaysSilentWhenMockedWithMockito(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of("demo/Gateway.java", """
                                package demo;
                                public interface Gateway { String fetch(); int status(); }
                                class GatewayImpl implements Gateway {
                                    public String fetch() { return "ok"; }
                                    public int status() { return 200; }
                                }
                                interface ClockPort { long now(); void tick(); }
                                class ClockPortImpl implements ClockPort {
                                    public long now() { return 1L; }
                                    public void tick() {}
                                }
                                interface UnmockedPort { String id(); int count(); }
                                class UnmockedPortImpl implements UnmockedPort {
                                    public String id() { return "x"; }
                                    public int count() { return 1; }
                                }
                                class App {
                                    public static void main(String[] args) {
                                        Gateway g = new GatewayImpl();
                                        g.fetch();
                                        ClockPort c = new ClockPortImpl();
                                        c.now();
                                        UnmockedPort u = new UnmockedPortImpl();
                                        u.id();
                                    }
                                }
                                """),
                Map.of(
                        "org/mockito/Mockito.java", """
                                package org.mockito;
                                public final class Mockito {
                                    public static <T> T mock(Class<T> type) { return null; }
                                }
                                """,
                        "org/mockito/Mock.java", "package org.mockito; public @interface Mock {}",
                        "demo/AppTest.java", """
                                package demo;
                                import org.mockito.Mock;
                                import org.mockito.Mockito;
                                class AppTest {
                                    @Mock ClockPort clock;
                                    void testMocks() {
                                        var gw = Mockito.mock(Gateway.class);
                                        gw.status();
                                        clock.tick();
                                    }
                                }
                                """),
                false,
                "single-impl-abstraction");
        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.UnmockedPort");
    }

    @Test
    void unwiredCodeRootsSpringServiceButFlagsUnreferencedDaggerInject(@TempDir Path dir) throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        Files.createDirectories(mainSrc.resolve("org/springframework/stereotype"));
        Files.createDirectories(mainSrc.resolve("javax/inject"));
        Files.createDirectories(mainSrc.resolve("demo"));

        Files.writeString(mainSrc.resolve("org/springframework/stereotype/Service.java"), """
                package org.springframework.stereotype;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Service {}
                """);
        Files.writeString(mainSrc.resolve("javax/inject/Inject.java"), """
                package javax.inject;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Inject {}
                """);
        Files.writeString(mainSrc.resolve("demo/Beans.java"), """
                package demo;
                import javax.inject.Inject;
                import org.springframework.stereotype.Service;
                @Service
                class SpringScannedBean {
                    void handle() {}
                }
                class UnreferencedDaggerBean {
                    @Inject
                    UnreferencedDaggerBean() {}
                }
                """);

        // Simulate dagger-2.51.jar on unit classpath so Dagger/Guice non-root semantics activate
        var fakeDaggerJar = dir.resolve("libs/dagger-2.51.jar");
        Files.createDirectories(fakeDaggerJar.getParent());
        try (var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(fakeDaggerJar))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(mainSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(fakeDaggerJar),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .contains("demo.UnreferencedDaggerBean")
                .doesNotContain("demo.SpringScannedBean");
    }

    @Test
    void inertConfigFieldChecksSpringConfigurationPropertiesRecord(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "org/springframework/boot/context/properties/ConfigurationProperties.java",
                        "package org.springframework.boot.context.properties; public @interface ConfigurationProperties { String value(); }",
                        "demo/AppProps.java",
                        """
                        package demo;
                        import org.springframework.boot.context.properties.ConfigurationProperties;
                        @ConfigurationProperties("app")
                        record AppProps(String usedUrl, int deadTimeout) {}
                        class App {
                            public static void main(String[] args) {
                                var props = new AppProps("https://example.com", 30);
                                System.out.println(props.usedUrl());
                            }
                        }
                        """),
                Map.of(),
                false,
                "inert-config-field");

        assertThat(r.findings()).extracting(Finding.Item::key).containsExactly("demo.AppProps#deadTimeout");
    }

    @Test
    void corpusPrecisionRegressionGuards(@TempDir Path dir) throws IOException {
        // 1. TYPE_USE @Nullable on array element (`@Nullable String[]`) must NOT fire overwide-contract
        var nullableArr = analyzeSingleProject(
                dir.resolve("nullable-arr"),
                Map.of(
                        "org/jspecify/annotations/Nullable.java", """
                        package org.jspecify.annotations;
                        import java.lang.annotation.*;
                        @Target(ElementType.TYPE_USE)
                        @Retention(RetentionPolicy.RUNTIME)
                        public @interface Nullable {}
                        """,
                        "demo/Arrays.java", """
                        package demo;
                        import org.jspecify.annotations.Nullable;
                        public class Arrays {
                            static @Nullable String[] elementsCanBeNull() {
                                return new @Nullable String[] { "a", null };
                            }
                            public static void main(String[] args) {
                                System.out.println(elementsCanBeNull().length);
                            }
                        }
                        """),
                Map.of(),
                false,
                "overwide-contract");
        assertThat(nullableArr.findings()).isEmpty();

        // 2. Anonymous class + named class = 2 implementations -> single-impl-abstraction stays silent
        var anonImpl = analyzeSingleProject(
                dir.resolve("anon-impl"), Map.of("demo/App.java", """
                        package demo;
                        interface Config {
                            Config NONE = new Config() {
                                @Override public String a() { return ""; }
                                @Override public int b() { return 0; }
                            };
                            String a();
                            int b();
                        }
                        class FileConfig implements Config {
                            @Override public String a() { return "f"; }
                            @Override public int b() { return 1; }
                        }
                        public class App {
                            public static void main(String[] args) {
                                Config c = args.length == 0 ? Config.NONE : new FileConfig();
                                System.out.println(c.a() + c.b());
                            }
                        }
                        """), Map.of(), false, "single-impl-abstraction");
        assertThat(anonImpl.findings()).isEmpty();

        // 3. Pass-through skips parameter-narrowing overloads and multi-field private delegates
        var ptGuards = analyzeSingleProject(
                dir.resolve("pt-guards"), Map.of("demo/PassGuards.java", """
                        package demo;
                        class Base {}
                        class Sub extends Base {}
                        class Inner { String base() { return "x"; } }
                        class Composite {
                            private final Inner delegate = new Inner();
                            private final int extra = 1;
                            String base() { return delegate.base(); }
                            int extra() { return extra; }
                        }
                        public class PassGuards {
                            static String handle(Base b) { return b.toString(); }
                            static String handleSub(Sub s) { return handle(s); }
                            public static void main(String[] args) {
                                System.out.println(handleSub(new Sub()) + new Composite().base() + new Composite().extra());
                            }
                        }
                        """), Map.of(), false, "pass-through");
        assertThat(ptGuards.findings()).isEmpty();

        // 4. Silent-exception skips observer error callbacks, NoSuchFileException probes, and close() cleanup logs
        var silentGuards = analyzeSingleProject(
                dir.resolve("silent-guards"),
                Map.of("demo/SilentGuards.java", """
                        package demo;
                        import java.io.Closeable;
                        import java.nio.file.Files;
                        import java.nio.file.NoSuchFileException;
                        import java.nio.file.Path;
                        public class SilentGuards {
                            static void observeError(Throwable t) { System.err.println(t); }
                            static String withObserver(Path p) {
                                try {
                                    return Files.readString(p);
                                } catch (Exception e) {
                                    observeError(e);
                                    return null;
                                }
                            }
                            static String optionalFile(Path p) throws Exception {
                                try {
                                    return Files.readString(p);
                                } catch (NoSuchFileException e) {
                                    return null;
                                }
                            }
                            static void safeClose(Closeable c) {
                                try {
                                    c.close();
                                } catch (Exception e) {
                                    System.err.println(e);
                                }
                            }
                            public static void main(String[] args) throws Exception {
                                withObserver(Path.of("a"));
                                optionalFile(Path.of("b"));
                                safeClose(() -> {});
                            }
                        }
                        """),
                Map.of(),
                false,
                "silent-exception");
        assertThat(silentGuards.findings()).isEmpty();

        // 5. Exception cause erasure skips ignored parse translations, still flags e.getMessage() erasure
        var causeGuards = analyzeSingleProject(
                dir.resolve("cause-guards"),
                Map.of("demo/CauseGuards.java", """
                        package demo;
                        public class CauseGuards {
                            static int okParse(String raw) {
                                try {
                                    return Integer.parseInt(raw);
                                } catch (NumberFormatException ignore) {
                                    throw new IllegalArgumentException("Invalid integer: " + raw);
                                }
                            }
                            static int unwrapCause(java.util.concurrent.Future<Integer> f) {
                                try {
                                    return f.get();
                                } catch (java.util.concurrent.ExecutionException e) {
                                    var cause = e.getCause();
                                    throw new IllegalStateException(cause);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(e);
                                }
                            }
                            static int badErasure(String raw) {
                                try {
                                    return Integer.parseInt(raw);
                                } catch (NumberFormatException e) {
                                    throw new RuntimeException(e.getMessage());
                                }
                            }
                            public static void main(String[] args) {
                                okParse("1");
                                unwrapCause(null);
                                badErasure("2");
                            }
                        }
                        """),
                Map.of(),
                false,
                "exception-cause-erasure");
        assertThat(causeGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badErasure"));

        // 6. Inert-config-field recognizes super-interface polymorphic reads and @Requires property refs
        var cfgGuards = analyzeSingleProject(
                dir.resolve("cfg-guards"),
                Map.of(
                        "io/micronaut/context/annotation/ConfigurationProperties.java",
                        "package io.micronaut.context.annotation; public @interface ConfigurationProperties { String value(); }",
                        "io/micronaut/context/annotation/Requires.java",
                        "package io.micronaut.context.annotation; public @interface Requires { String property(); String value() default \"\"; }",
                        "demo/Cfg.java",
                        """
                        package demo;
                        import io.micronaut.context.annotation.ConfigurationProperties;
                        import io.micronaut.context.annotation.Requires;
                        interface AiConfig { int limit(); }
                        @ConfigurationProperties("app.ai")
                        record ProviderConfig(boolean enabled, int limit, int deadSetting) implements AiConfig {}
                        @Requires(property = "app.ai.enabled", value = "true")
                        class Runner {
                            static int read(AiConfig cfg) { return cfg.limit(); }
                            public static void main(String[] args) {
                                System.out.println(read(new ProviderConfig(true, 10, 5)));
                            }
                        }
                        """),
                Map.of(),
                false,
                "inert-config-field");
        assertThat(cfgGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.ProviderConfig#deadSetting");

        // 7. JVM cache-line padding fields (`p10..p13`) stay silent in unwired-code
        var padGuards = analyzeSingleProject(
                dir.resolve("pad-guards"), Map.of("demo/RingBuffer.java", """
                        package demo;
                        public class RingBuffer {
                            protected byte p10, p11, p12, p13;
                            private int deadField;
                            public static void main(String[] args) {
                                System.out.println(new RingBuffer());
                            }
                        }
                        """), Map.of(), false, "unwired-code");
        assertThat(padGuards.findings()).extracting(Finding.Item::key).containsExactly("demo.RingBuffer#deadField");

        // 8. Immutable class UOE stays silent in fake-implementation; plain/TODO UOE still fires
        var immutGuards = analyzeSingleProject(
                dir.resolve("immut-guards"),
                Map.of("demo/ImmutableSet.java", """
                        package demo;
                        public class ImmutableSet {
                            void add(String s) { throw new UnsupportedOperationException("ImmutableSet doesn't support add"); }
                            public static void main(String[] args) {
                                new ImmutableSet().add("x");
                                new RegularService().stub();
                            }
                        }
                        class RegularService {
                            void stub() { throw new UnsupportedOperationException("TODO implement"); }
                        }
                        """),
                Map.of(),
                false,
                "fake-implementation");
        assertThat(immutGuards.findings()).extracting(Finding.Item::key).containsExactly("demo.RegularService#stub()");

        // 9. CompletableFuture.allOf(...).thenApply(v -> list.stream().map(CompletableFuture::join)) stays silent
        var allOfGuards = analyzeSingleProject(
                dir.resolve("allof-guards"), Map.of("demo/AllOf.java", """
                        package demo;
                        import java.util.List;
                        import java.util.concurrent.CompletableFuture;
                        public class AllOf {
                            static CompletableFuture<List<String>> combine(List<CompletableFuture<String>> futs) {
                                var all = CompletableFuture.allOf(futs.toArray(new CompletableFuture[0]));
                                return all.thenApply(v -> futs.stream().map(CompletableFuture::join).toList());
                            }
                            public static void main(String[] args) {
                                combine(List.of());
                            }
                        }
                        """), Map.of(), false, "blocking-in-async");
        assertThat(allOfGuards.findings()).isEmpty();

        // 10. JUnit @MethodSource keeps referenced factory methods alive across inheritance; unreferenced still fires
        var methodSourceGuards = analyzeSingleProject(
                dir.resolve("method-source-guards"),
                Map.of(
                        "org/junit/jupiter/params/ParameterizedTest.java",
                        "package org.junit.jupiter.params; public @interface ParameterizedTest {}",
                        "org/junit/jupiter/params/provider/MethodSource.java",
                        "package org.junit.jupiter.params.provider; import java.lang.annotation.*; @Retention(RetentionPolicy.RUNTIME) public @interface MethodSource { String[] value() default {}; }",
                        "demo/BaseFixture.java",
                        """
                        package demo;
                        import java.util.stream.Stream;
                        import org.junit.jupiter.params.ParameterizedTest;
                        import org.junit.jupiter.params.provider.MethodSource;
                        public abstract class BaseFixture {
                            static Stream<String> sharedCases() { return Stream.of("a", "b"); }
                            static Stream<String> trulyUnused() { return Stream.of("x"); }
                            @ParameterizedTest
                            @MethodSource("sharedCases")
                            void runCase(String s) { System.out.println(s); }
                        }
                        """),
                Map.of(),
                false,
                "unwired-code");
        assertThat(methodSourceGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.BaseFixture#trulyUnused()");

        // 11. Cause-wrapping helper returning Throwable stays silent; String-formatting helper still fires
        var wrapHelperGuards = analyzeSingleProject(
                dir.resolve("wrap-helper-guards"),
                Map.of("demo/WrapHelper.java", """
                        package demo;
                        class DomainEx extends RuntimeException {
                            DomainEx(Throwable t) { super(t); }
                            DomainEx(String m) { super(m); }
                        }
                        public class WrapHelper {
                            static RuntimeException wrap(Throwable t) { return new IllegalStateException("wrapped", t); }
                            static String format(Throwable t) { return "err: " + t.getMessage(); }
                            static void okWrap() {
                                try {
                                    Integer.parseInt("x");
                                } catch (NumberFormatException e) {
                                    throw new DomainEx(wrap(e));
                                }
                            }
                            static void badWrap() {
                                try {
                                    Integer.parseInt("x");
                                } catch (NumberFormatException e) {
                                    throw new DomainEx(format(e));
                                }
                            }
                            public static void main(String[] args) { okWrap(); badWrap(); }
                        }
                        """),
                Map.of(),
                false,
                "exception-cause-erasure");
        assertThat(wrapHelperGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badWrap"));

        // 12. Domain try* probe, clone() CloneNotSupportedException, and Files.delete cleanup stay silent;
        // generic try* catching Exception still fires
        var silentDomainGuards = analyzeSingleProject(
                dir.resolve("silent-domain-guards"),
                Map.of("demo/SilentDomain.java", """
                        package demo;
                        import java.nio.file.Files;
                        import java.nio.file.Path;
                        class CapacityException extends Exception {}
                        public class SilentDomain implements Cloneable {
                            static boolean tryPublish() {
                                try {
                                    if (System.nanoTime() == 0) throw new CapacityException();
                                    return true;
                                } catch (CapacityException e) {
                                    return false;
                                }
                            }
                            static boolean tryGenericBad() {
                                try {
                                    return System.nanoTime() > 0;
                                } catch (Exception e) {
                                    return false;
                                }
                            }
                            static void removeTmp(Path p) {
                                try {
                                    Files.deleteIfExists(p);
                                } catch (Exception e) {
                                    System.err.println(e);
                                }
                            }
                            @Override
                            public Object clone() {
                                try {
                                    return super.clone();
                                } catch (CloneNotSupportedException e) {
                                    return null;
                                }
                            }
                            public static void main(String[] args) {
                                tryPublish();
                                tryGenericBad();
                                removeTmp(Path.of("x"));
                                new SilentDomain().clone();
                            }
                        }
                        """),
                Map.of(),
                false,
                "silent-exception");
        assertThat(silentDomainGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("tryGenericBad"));

        // 13. time-in-test skips @Timeout tests, lambda callbacks, @Override stubs, and SUT input Instant.now();
        // still flags real flaky Thread.sleep in asserting test and fluent assertThat(x).isBefore(Instant.now())
        var timeGuards = analyzeSingleProject(
                dir.resolve("time-guards"),
                Map.of(
                        "org/junit/jupiter/api/Test.java",
                        "package org.junit.jupiter.api; public @interface Test {}",
                        "org/junit/jupiter/api/Timeout.java",
                        "package org.junit.jupiter.api; public @interface Timeout { long value(); }",
                        "demo/TimeGuardsTest.java",
                        """
                        package demo;
                        import java.time.Instant;
                        import org.junit.jupiter.api.Test;
                        import org.junit.jupiter.api.Timeout;
                        class Sut {
                            static String create(Instant ts) { return ts.toString(); }
                            static void runWithLock(Runnable r) { r.run(); }
                            static InstantAssert assertThat(Object o) { return new InstantAssert(); }
                            static void assertEquals(int a, int b) {}
                            static class InstantAssert {
                                void isNotNull() {}
                                void isBefore(Instant i) {}
                            }
                        }
                        class SlowStub implements Runnable {
                            @Override
                            public void run() {
                                try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            }
                        }
                        public class TimeGuardsTest {
                            @Test
                            @Timeout(1)
                            void timeoutBehavior() throws Exception {
                                Thread.sleep(200);
                            }
                            @Test
                            void callbackAndInputData() {
                                Sut.runWithLock(() -> {
                                    try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                });
                                Sut.assertThat(Sut.create(Instant.now())).isNotNull();
                                new SlowStub().run();
                            }
                            @Test
                            void flakySleep() throws Exception {
                                Thread.sleep(50);
                                Sut.assertEquals(1, 1);
                            }
                            @Test
                            void flakyWallClockAssertion() {
                                Sut.assertThat(Instant.EPOCH).isBefore(Instant.now());
                            }
                        }
                        """),
                Map.of(),
                false,
                "time-in-test");
        assertThat(timeGuards.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).containsAnyOf("flakySleep", "flakyWallClockAssertion"))
                .hasSize(2);

        // 14. silent-exception skips structured best-effort log(e), logged fallback, commented empty catch,
        // and anonymous clone(); still flags log(e.getMessage()) without e, printStackTrace(), bare/TODO empty catch,
        // and unlogged silent fallback
        var silentPrecisionGuards = analyzeSingleProject(
                dir.resolve("silent-precision-guards"),
                Map.of("demo/SilentPrecision.java", """
                        package demo;
                        public class SilentPrecision {
                            static class Logger {
                                void warn(String msg, Throwable t) {}
                                void error(String msg) {}
                            }
                            static final Logger log = new Logger();
                            static void okBestEffortLog() {
                                try { Integer.parseInt("x"); } catch (Exception e) { log.warn("best effort", e); }
                            }
                            static String okLoggedFallback() {
                                try { return String.valueOf(Integer.parseInt("x")); }
                                catch (Exception e) { log.warn("bad row", e); return null; }
                            }
                            static void okCommentedEmpty() {
                                try { Integer.parseInt("x"); } catch (Exception e) { /* intentional fallback */ }
                            }
                            static Object okAnonClone() {
                                return new Cloneable() {
                                    @Override public Object clone() {
                                        try { return super.clone(); } catch (CloneNotSupportedException e) { return null; }
                                    }
                                };
                            }
                            static void okUninterruptibleLoop() {
                                boolean interrupted = false;
                                try {
                                    Thread.sleep(1);
                                } catch (InterruptedException e) {
                                    interrupted = true;
                                } finally {
                                    if (interrupted) Thread.currentThread().interrupt();
                                }
                            }
                            static void badMessageOnlyLog() {
                                try { Integer.parseInt("x"); } catch (Exception e) { log.error(e.getMessage()); }
                            }
                            static void badPrintStackTrace() {
                                try { Integer.parseInt("x"); } catch (Exception e) { e.printStackTrace(); }
                            }
                            static void badBareEmpty() {
                                try { Integer.parseInt("x"); } catch (Exception e) {}
                            }
                            static void badTodoEmpty() {
                                try { Integer.parseInt("x"); } catch (Exception e) { /* TODO handle */ }
                            }
                            static String badSilentFallback() {
                                try { return String.valueOf(Integer.parseInt("x")); } catch (Exception e) { return null; }
                            }
                            public static void main(String[] args) {
                                okBestEffortLog(); okLoggedFallback(); okCommentedEmpty(); okAnonClone(); okUninterruptibleLoop();
                                badMessageOnlyLog(); badPrintStackTrace(); badBareEmpty(); badTodoEmpty(); badSilentFallback();
                            }
                        }
                        """),
                Map.of(),
                false,
                "silent-exception");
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
        var fakePrecisionGuards = analyzeSingleProject(
                dir.resolve("fake-precision-guards"),
                Map.of("demo/FakePrecision.java", """
                        package demo;
                        interface MyContract {
                            void remove();
                            void limit();
                            void sync();
                        }
                        public class FakePrecision implements MyContract {
                            @Override public void remove() { throw new UnsupportedOperationException(); }
                            @Override public void limit() { throw new UnsupportedOperationException("TODO"); }
                            @Override public void sync() { /* TODO implement */ }
                            void ownStub() { throw new UnsupportedOperationException(); }
                            public static void main(String[] args) {
                                var f = new FakePrecision();
                                f.remove(); f.limit(); f.sync(); f.ownStub();
                            }
                        }
                        """),
                Map.of(),
                false,
                "fake-implementation");
        assertThat(fakePrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.FakePrecision#limit()", "demo.FakePrecision#sync()", "demo.FakePrecision#ownStub()");

        // 16. exception-cause-erasure skips narrow domain parse translation without e,
        // still flags broad/infra catch (IOException) and message-copying catch without cause
        var causePrecisionGuards = analyzeSingleProject(
                dir.resolve("cause-precision-guards"),
                Map.of("demo/CausePrecision.java", """
                        package demo;
                        import java.io.IOException;
                        class ConfigEx extends RuntimeException {
                            ConfigEx(String msg) { super(msg); }
                            ConfigEx(String msg, Throwable cause) { super(msg, cause); }
                        }
                        public class CausePrecision {
                            static int okNarrowTranslation(String s) {
                                try { return Integer.parseInt(s); }
                                catch (NumberFormatException e) { throw new ConfigEx("bad number: " + s); }
                            }
                            static void badInfraErasure() {
                                try { throw new IOException("disk"); }
                                catch (IOException e) { throw new ConfigEx("disk failed"); }
                            }
                            static int badMessageCopy(String s) {
                                try { return Integer.parseInt(s); }
                                catch (NumberFormatException e) { throw new ConfigEx("bad: " + e.getMessage()); }
                            }
                            public static void main(String[] args) {
                                okNarrowTranslation("1"); badInfraErasure(); badMessageCopy("2");
                            }
                        }
                        """),
                Map.of(),
                false,
                "exception-cause-erasure");
        assertThat(causePrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .hasSize(2)
                .allSatisfy(k -> assertThat(k).containsAnyOf("badInfraErasure", "badMessageCopy"));

        // 17. Spring @Bean/@PostConstruct pass-throughs, @ConditionalOnProperty(prefix, name),
        // and nested @ConfigurationProperties setters stay silent
        var springFiles = Map.of(
                "org/springframework/context/annotation/Bean.java",
                "package org.springframework.context.annotation; public @interface Bean {}",
                "org/springframework/boot/autoconfigure/condition/ConditionalOnProperty.java",
                "package org.springframework.boot.autoconfigure.condition; public @interface ConditionalOnProperty { String prefix() default \"\"; String name() default \"\"; String havingValue() default \"\"; }",
                "org/springframework/boot/context/properties/ConfigurationProperties.java",
                "package org.springframework.boot.context.properties; public @interface ConfigurationProperties { String prefix() default \"\"; }",
                "demo/SpringGuards.java",
                """
                        package demo;
                        import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                        import org.springframework.boot.context.properties.ConfigurationProperties;
                        import org.springframework.context.annotation.Bean;
                        @ConfigurationProperties(prefix = "app.chat")
                        public class SpringGuards {
                            private boolean enabled;
                            public static class Nested {
                                private String model;
                                public void setModel(String m) { this.model = m; }
                                public String getModel() { return model; }
                            }
                            private Nested nested = new Nested();
                            public Nested getNested() { return nested; }
                            static String make() { return "ok"; }
                            @Bean
                            @ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
                            String chatBean() { return make(); }
                            public static void main(String[] args) {
                                var g = new SpringGuards();
                                System.out.println(g.getNested().getModel() + g.chatBean());
                            }
                        }
                        """);
        assertThat(analyzeSingleProject(dir.resolve("spring-pt"), springFiles, Map.of(), false, "pass-through")
                        .findings())
                .isEmpty();
        assertThat(analyzeSingleProject(dir.resolve("spring-cfg"), springFiles, Map.of(), false, "inert-config-field")
                        .findings())
                .isEmpty();
        assertThat(analyzeSingleProject(dir.resolve("spring-uw"), springFiles, Map.of(), false, "unwired-code")
                        .findings())
                .noneMatch(f -> f.key().contains("setModel"));
    }

    @Test
    void annotationProcessorGeneratedMapperAndSpringDataProjectionsStayLive(@TempDir Path dir) throws IOException {
        // 1. Annotation processor generating *MapperImpl (MapStruct pattern) keeps projection getters live
        //    even without any reflective serializer on the classpath, and does not trigger single-impl-abstraction.
        var apRoot = dir.resolve("ap-mapper");
        var apJar = buildMiniMapperApJar(apRoot.resolve("ap-build"));
        var apSrc = apRoot.resolve("src/main/java");
        Files.createDirectories(apSrc.resolve("demo/mapper"));
        Files.writeString(
                apSrc.resolve("demo/mapper/RowDto.java"),
                "package demo.mapper; public record RowDto(String userLogin, String realmId) {}");
        Files.writeString(apSrc.resolve("demo/mapper/Mapper.java"), """
                package demo.mapper;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.CLASS)
                public @interface Mapper {}
                """);
        Files.writeString(apSrc.resolve("demo/mapper/GrantRepairCandidateMapper.java"), """
                package demo.mapper;
                @Mapper
                public interface GrantRepairCandidateMapper {
                    RowDto toRow(GrantRepairCandidateProjection projection);

                    interface GrantRepairCandidateProjection {
                        String getUserLogin();
                        String getRealmId();
                    }
                }
                """);
        Files.writeString(apSrc.resolve("demo/mapper/PlainContract.java"), """
                package demo.mapper;
                public interface PlainContract {
                    String value();
                }
                """);
        Files.writeString(apSrc.resolve("demo/mapper/App.java"), """
                package demo.mapper;
                public class App {
                    public static void main(String[] args) {
                        GrantRepairCandidateMapper m = null;
                        PlainContract c = null;
                        System.out.println(m + ":" + c);
                    }
                    static void trulyDeadHelper() {}
                }
                """);
        var apUnit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(apSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(apJar),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var apModel = new BuildModel(apRoot, List.of(apUnit), Set.of(), List.of(), List.of());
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
        var modelSrc = projRoot.resolve("model/src/main/java");
        var appSrc = projRoot.resolve("app/src/main/java");
        Files.createDirectories(modelSrc.resolve("demo/proj"));
        Files.createDirectories(appSrc.resolve("demo/app"));
        Files.writeString(modelSrc.resolve("demo/proj/BaseProjection.java"), """
                package demo.proj;
                public interface BaseProjection {
                    String getId();
                }
                """);
        Files.writeString(modelSrc.resolve("demo/proj/UserProjection.java"), """
                package demo.proj;
                public interface UserProjection extends BaseProjection {
                    String getUserLogin();
                }
                """);
        Files.writeString(modelSrc.resolve("demo/proj/DeadProjection.java"), """
                package demo.proj;
                public interface DeadProjection {
                    String getUnused();
                }
                """);
        Files.writeString(appSrc.resolve("demo/app/UserApp.java"), """
                package demo.app;
                import demo.proj.UserProjection;
                import java.util.List;
                public class UserApp {
                    static List<UserProjection> findAll() { return List.of(); }
                    public static void main(String[] args) {
                        System.out.println(findAll().size());
                    }
                }
                """);
        var fakeSpringDataJar = projRoot.resolve("spring-data-jpa-3.3.0.jar");
        try (var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(fakeSpringDataJar))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var modelUnit = new BuildModel.UnitModel(
                ":model/main",
                ":model",
                "main",
                false,
                false,
                List.of(modelSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var appUnit = new BuildModel.UnitModel(
                ":app/main",
                ":app",
                "main",
                false,
                false,
                List.of(appSrc),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(fakeSpringDataJar),
                List.of(),
                List.of(":model/main"),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var projModel = new BuildModel(projRoot, List.of(modelUnit, appUnit), Set.of(), List.of(), List.of());
        var projReport = Analyzer.analyze(
                        projModel, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                .report();
        assertThat(projReport.findings()).extracting(Finding.Item::key).containsExactly("demo.proj.DeadProjection");
    }

    @Test
    void overwideVisibilitySkipsConstraintValidatorsAndClassLiteralReflectiveTypes(@TempDir Path dir)
            throws IOException {
        var files = new java.util.LinkedHashMap<String, String>();
        files.put("jakarta/validation/Constraint.java", """
                package jakarta.validation;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Constraint { Class<?>[] validatedBy(); }
                """);
        files.put("jakarta/validation/ConstraintValidator.java", """
                package jakarta.validation;
                public interface ConstraintValidator<A, T> { boolean isValid(T value); }
                """);
        files.put("demo/validation/NotBlankIfNotNull.java", """
                package demo.validation;
                import jakarta.validation.Constraint;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                @Constraint(validatedBy = NotBlankIfNotNullValidator.class)
                public @interface NotBlankIfNotNull {}
                """);
        files.put("demo/validation/NotBlankIfNotNullValidator.java", """
                package demo.validation;
                import jakarta.validation.ConstraintValidator;
                public class NotBlankIfNotNullValidator implements ConstraintValidator<NotBlankIfNotNull, String> {
                    public NotBlankIfNotNullValidator() {}
                    @Override
                    public boolean isValid(String value) { return value == null || !value.isBlank(); }
                }
                """);
        files.put("demo/validation/CustomHook.java", """
                package demo.validation;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface CustomHook { Class<?> handler(); }
                """);
        files.put("demo/validation/ReflectiveHandler.java", """
                package demo.validation;
                public class ReflectiveHandler {
                    public ReflectiveHandler() {}
                }
                """);
        files.put("demo/validation/RegularHelper.java", """
                package demo.validation;
                public class RegularHelper {
                    public String work() { return "ok"; }
                }
                """);
        files.put("demo/validation/Driver.java", """
                package demo.validation;
                @CustomHook(handler = ReflectiveHandler.class)
                public class Driver {
                    public static void main(String[] args) {
                        System.out.println(new RegularHelper().work() + new NotBlankIfNotNullValidator().isValid("a"));
                    }
                }
                """);
        files.put("demo/dto/Req.java", """
                package demo.dto;
                import demo.validation.NotBlankIfNotNull;
                public record Req(@NotBlankIfNotNull String name) {}
                """);

        var report = analyzeSingleProject(dir.resolve("validator"), files, Map.of(), false, "overwide-visibility");
        assertThat(report.findings())
                .noneMatch(f -> f.key().contains("NotBlankIfNotNullValidator"))
                .noneMatch(f -> f.key().contains("ReflectiveHandler"))
                .anyMatch(f -> f.key().equals("demo.validation.RegularHelper"));
    }

    @Test
    void graphqlSchemaFieldsKeepMatchingGettersLiveWhileReportingTrulyDeadGetters(@TempDir Path dir)
            throws IOException {
        var root = dir.resolve("graphql-app");
        var src = root.resolve("src/main/java");
        var res = root.resolve("src/main/resources/schema");
        Files.createDirectories(src.resolve("demo/graphql"));
        Files.createDirectories(res);

        Files.writeString(res.resolve("lb.graphql"), """
                # GraphQL schema with comments, descriptions, directives, and extend type
                type Query {
                    listener(id: ID!): Listener
                }

                "Load balancer listener"
                type Listener {
                    name: String!
                    \"\"\"Default backend pool with args\"\"\"
                    defaultPool(filter: PoolFilter = { active: true }): Pool @deprecated(reason: "keep")
                    enabled: Boolean!
                }

                extend type Listener {
                    inheritedTag: String
                }

                type Pool {
                    name: String
                }

                input PoolFilter {
                    active: Boolean
                }
                """);

        Files.writeString(src.resolve("demo/graphql/BaseListener.java"), """
                package demo.graphql;
                public abstract class BaseListener {
                    private final String tag;
                    protected BaseListener(String tag) { this.tag = tag; }
                    public String getInheritedTag() { return tag; }
                }
                """);
        Files.writeString(src.resolve("demo/graphql/Listener.java"), """
                package demo.graphql;
                public class Listener extends BaseListener {
                    private final String name;
                    private final Pool pool;
                    private final boolean enabled;

                    public Listener(String name, Pool pool, boolean enabled, String tag) {
                        super(tag);
                        this.name = name;
                        this.pool = pool;
                        this.enabled = enabled;
                    }

                    public String getName() { return name; }
                    public Pool getDefaultPool() { return pool; }
                    public boolean isEnabled() { return enabled; }
                    public String getTrulyDeadGetter() { return "dead"; }

                    public record Pool(String name) {}
                }
                """);
        Files.writeString(src.resolve("demo/graphql/App.java"), """
                package demo.graphql;
                public class App {
                    public static void main(String[] args) {
                        var l = new Listener("l1", new Listener.Pool("p1"), true, "t1");
                        System.out.println(l.getName());
                    }
                }
                """);

        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(src),
                List.of(),
                List.of(),
                List.of(),
                List.of(root.resolve("src/main/resources")),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                        model,
                        Configuration.EMPTY,
                        Set.of("unwired-code", "write-only-state"),
                        null,
                        Map.of(),
                        Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.graphql.Listener#getTrulyDeadGetter()");
    }

    @Test
    void graphqlSchemaMatchesGettersEvenWhenSchemaTypeNameDiffersFromJavaClassName(@TempDir Path dir)
            throws IOException {
        var root = dir.resolve("graphql-renamed");
        var src = root.resolve("src/main/java");
        var res = root.resolve("src/main/resources/schema");
        Files.createDirectories(src.resolve("demo/salt"));
        Files.createDirectories(res);

        Files.writeString(res.resolve("lb.graphql"), """
                type Query {
                    loadBalancer: LoadBalancerInstallation
                }

                type LoadBalancerInstallation {
                    listeners: [LbListener]
                }

                type LbListener {
                    name: String
                    defaultPool: LbPool
                }

                type LbPool {
                    name: String
                    healthMonitor: String
                }
                """);

        Files.writeString(src.resolve("demo/salt/LoadBalancerInstallation.java"), """
                package demo.salt;
                import java.util.List;
                public class LoadBalancerInstallation {
                    private final List<Listener> listeners;
                    public LoadBalancerInstallation(List<Listener> listeners) { this.listeners = listeners; }
                    public List<Listener> getListeners() { return listeners; }

                    public static class Listener {
                        private final String name;
                        private final Pool pool;
                        public Listener(String name, Pool pool) { this.name = name; this.pool = pool; }
                        public String getName() { return name; }
                        public Pool getDefaultPool() { return pool; }
                        public String getNeverInSchema() { return "unused"; }
                    }

                    public static class Pool {
                        private final String name;
                        private final String monitor;
                        public Pool(String name, String monitor) { this.name = name; this.monitor = monitor; }
                        public String getName() { return name; }
                        public String getHealthMonitor() { return monitor; }
                    }
                }
                """);
        Files.writeString(src.resolve("demo/salt/App.java"), """
                package demo.salt;
                import java.util.List;
                public class App {
                    public static void main(String[] args) {
                        var lb = new LoadBalancerInstallation(List.of(
                                new LoadBalancerInstallation.Listener("l1", new LoadBalancerInstallation.Pool("p1", "http"))));
                        System.out.println(lb.getListeners().get(0).getName());
                    }
                }
                """);

        var unit = new BuildModel.UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(src),
                List.of(),
                List.of(),
                List.of(),
                List.of(root.resolve("src/main/resources")),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                        model,
                        Configuration.EMPTY,
                        Set.of("unwired-code", "write-only-state"),
                        null,
                        Map.of(),
                        Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.salt.LoadBalancerInstallation.Listener#getNeverInSchema()");
    }

    @Test
    void writeOnlyStateExemptsFeignQueryMapAndReflectivePayloadParameters(@TempDir Path dir) throws IOException {
        var files = new java.util.LinkedHashMap<String, String>();
        files.put("feign/QueryMap.java", """
                package feign;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface QueryMap {}
                """);
        files.put("org/springframework/cloud/openfeign/SpringQueryMap.java", """
                package org.springframework.cloud.openfeign;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface SpringQueryMap {}
                """);
        files.put("demo/BaseQuery.java", """
                package demo;
                public class BaseQuery {
                    private final String tenantId;
                    protected BaseQuery(String tenantId) { this.tenantId = tenantId; }
                }
                """);
        files.put("demo/ScopeFilter.java", """
                package demo;
                public final class ScopeFilter {
                    private final String env;
                    public ScopeFilter(String env) { this.env = env; }
                }
                """);
        files.put("demo/GrantsQuery.java", """
                package demo;
                public final class GrantsQuery extends BaseQuery {
                    private final String projectId;
                    private final String billingAccountId;
                    private final ScopeFilter scope;
                    public GrantsQuery(String tenantId, String projectId, String billingAccountId, ScopeFilter scope) {
                        super(tenantId);
                        this.projectId = projectId;
                        this.billingAccountId = billingAccountId;
                        this.scope = scope;
                    }
                }
                """);
        files.put("demo/SpringFilter.java", """
                package demo;
                public final class SpringFilter {
                    private final int limit;
                    public SpringFilter(int limit) { this.limit = limit; }
                }
                """);
        files.put("demo/GrantsApi.java", """
                package demo;
                import feign.QueryMap;
                import org.springframework.cloud.openfeign.SpringQueryMap;
                public interface GrantsApi {
                    String getUserGrants(@QueryMap GrantsQuery query);
                    String list(@SpringQueryMap SpringFilter filter);
                }
                """);
        files.put("demo/App.java", """
                package demo;
                public class App {
                    private int trulyWriteOnly;
                    public static void main(String[] args) {
                        var app = new App();
                        app.trulyWriteOnly = 42;
                        GrantsApi api = null;
                        var q = new GrantsQuery("t1", "p1", null, new ScopeFilter("prod"));
                        var f = new SpringFilter(10);
                        System.out.println(api + ":" + q + ":" + f);
                    }
                }
                """);

        var report = analyzeSingleProject(dir.resolve("feign-qm"), files, Map.of(), false, "write-only-state");
        assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.App#trulyWriteOnly");
    }

    private static Path buildMiniMapperApJar(Path workDir) throws IOException {
        var apSrc = workDir.resolve("src");
        var apClasses = workDir.resolve("classes");
        Files.createDirectories(apSrc.resolve("testap"));
        Files.createDirectories(apClasses);
        var apJava = apSrc.resolve("testap/MiniMapperAp.java");
        Files.writeString(apJava, """
                package testap;
                import java.io.IOException;
                import java.util.Set;
                import javax.annotation.processing.AbstractProcessor;
                import javax.annotation.processing.RoundEnvironment;
                import javax.annotation.processing.SupportedAnnotationTypes;
                import javax.annotation.processing.SupportedSourceVersion;
                import javax.lang.model.SourceVersion;
                import javax.lang.model.element.TypeElement;
                @SupportedAnnotationTypes("demo.mapper.Mapper")
                @SupportedSourceVersion(SourceVersion.RELEASE_21)
                public class MiniMapperAp extends AbstractProcessor {
                    private boolean done;
                    @Override
                    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
                        if (done || annotations.isEmpty()) return false;
                        done = true;
                        try {
                            try (var w = processingEnv.getFiler()
                                    .createSourceFile("demo.mapper.GrantRepairCandidateMapperImpl").openWriter()) {
                                w.write(\"""
                                        package demo.mapper;
                                        public class GrantRepairCandidateMapperImpl implements GrantRepairCandidateMapper {
                                            @Override
                                            public RowDto toRow(GrantRepairCandidateProjection p) {
                                                return new RowDto(p.getUserLogin(), p.getRealmId());
                                            }
                                        }
                                        \""");
                            }
                            try (var w = processingEnv.getFiler()
                                    .createSourceFile("demo.mapper.PlainContractImpl").openWriter()) {
                                w.write(\"""
                                        package demo.mapper;
                                        public class PlainContractImpl implements PlainContract {
                                            @Override
                                            public String value() { return "gen"; }
                                        }
                                        \""");
                            }
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                        return true;
                    }
                }
                """);
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        try (var fm =
                compiler.getStandardFileManager(null, java.util.Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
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
        try (var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("META-INF/services/javax.annotation.processing.Processor"));
            zos.write("testap.MiniMapperAp\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("testap/MiniMapperAp.class"));
            zos.write(Files.readAllBytes(apClasses.resolve("testap/MiniMapperAp.class")));
            zos.closeEntry();
        }
        return jar;
    }
}
