package io.github.onemorelint.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Positive and silence-guard tests covering all 14 jakiri rules against real javac analysis.
 */
final class RulesSuiteTest {
    private static Finding.Report analyzeSingleProject(
            Path dir,
            Map<String, String> mainFiles,
            Map<String, String> testFiles,
            boolean isLibrary,
            String rule
    ) throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        Files.createDirectories(mainSrc);
        for (var e : mainFiles.entrySet()) {
            var p = mainSrc.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        var units = new ArrayList<BuildModel.UnitModel>();
        units.add(new BuildModel.UnitModel(
                ":/main", ":", "main", dir, dir.resolve("build"),
                false, isLibrary, List.of(mainSrc), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        ));
        if (!testFiles.isEmpty()) {
            Files.createDirectories(testSrc);
            for (var e : testFiles.entrySet()) {
                var p = testSrc.resolve(e.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, e.getValue());
            }
            units.add(new BuildModel.UnitModel(
                    ":/test", ":", "test", dir, dir.resolve("build"),
                    true, false, List.of(testSrc), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(":/main"), 21, "21", "21", "UTF-8", List.of(), 21, null
            ));
        }
        var model = new BuildModel(dir, units, Set.of(), Set.of(), List.of(), List.of(), List.of());
        return Analyzer.analyze(model, Config.EMPTY, Set.of(rule), null, Map.of(), Set.of()).report();
    }

    @Test
    void unwiredCodeReportsDeadClusterAndHonorsJpmsAndGuards(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir.resolve("cluster"), Map.of(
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
                "demo/DeadB.java", "package demo; class DeadB { static void b() { DeadA.a(); } }"
        ), Map.of(), false, "unwired-code");

        assertThat(r.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder("demo.DeadA", "demo.DeadB");

        // Published library with JPMS module-info: exported public class stays live, unexported public class is flagged!
        var jpms = analyzeSingleProject(dir.resolve("jpms"), Map.of(
                "module-info.java", "module demo.lib { exports demo.api; }",
                "demo/api/PublicApi.java", "package demo.api; public class PublicApi { public void call() {} }",
                "demo/internal/HiddenDead.java", "package demo.internal; public class HiddenDead { public void nope() {} }"
        ), Map.of(), true, "unwired-code");

        assertThat(jpms.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.internal.HiddenDead");
    }

    @Test
    void singleImplAbstractionSilenceGuards(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/Func.java", """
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
                        """
        ), Map.of(), false, "single-impl-abstraction");
        assertThat(r.findings()).isEmpty();

        // Published library interface stays silent
        var lib = analyzeSingleProject(dir.resolve("lib"), Map.of(
                "demo/Api.java", "package demo; public interface Api { void a(); void b(); }",
                "demo/ApiImpl.java", "package demo; class ApiImpl implements Api { public void a() {} public void b() {} }"
        ), Map.of(), true, "single-impl-abstraction");
        assertThat(lib.findings()).isEmpty();
    }

    @Test
    void passThroughSilenceGuardsForOverrideVisibilityJdkDomainAndMethodRef(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "pass-through");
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
        var silent = analyzeSingleProject(dir.resolve("s"), Map.of("demo/App.java", code), Map.of(), false, "silent-exception");
        assertThat(silent.findings()).hasSize(2); // InterruptedException ignored + log-and-swallow; IOException ignored stays silent

        var erased = analyzeSingleProject(dir.resolve("e"), Map.of("demo/App.java", code), Map.of(), false, "exception-cause-erasure");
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
                "time-in-test"
        );
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void singleImplAbstractionReportsAndRespectsSecondImpl(@TempDir Path dir) throws IOException {
        var single = analyzeSingleProject(dir.resolve("single"), Map.of(
                "demo/Service.java", """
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
                        """
        ), Map.of(), false, "single-impl-abstraction");
        assertThat(single.findings()).hasSize(1);

        var dual = analyzeSingleProject(dir.resolve("dual"), Map.of(
                "demo/Service.java", """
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
                        """
        ), Map.of(), false, "single-impl-abstraction");
        assertThat(dual.findings()).isEmpty();
    }

    @Test
    void passThroughReportsHollowWrapperAndSkipsSynchronized(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "pass-through");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("#find("));
    }

    @Test
    void overwideContractReportsNullableAndOptional(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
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
                        """
        ), Map.of(), false, "overwide-contract");

        assertThat(r.findings())
                .hasSize(2)
                .anySatisfy(f -> assertThat(f.key()).contains("param:name"))
                .anySatisfy(f -> assertThat(f.key()).contains("alwaysPresent").endsWith("#return"));
    }

    @Test
    void writeOnlyStateReportsAndSkipsAliasedParameterCollection(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "write-only-state");

        assertThat(r.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.App#deadLog");
    }

    @Test
    void fakeImplementationReportsPlaceholderStub(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/App.java", """
                        package demo;
                        public class App {
                            void work() {
                                throw new UnsupportedOperationException("TODO implement");
                            }
                            public static void main(String[] args) { new App().work(); }
                        }
                        """
        ), Map.of(), false, "fake-implementation");
        assertThat(r.findings()).hasSize(1);
    }

    @Test
    void inertConfigFieldReportsUnusedValueField(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "org/springframework/beans/factory/annotation/Value.java",
                "package org.springframework.beans.factory.annotation; public @interface Value { String value(); }",
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "inert-config-field");

        assertThat(r.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.App#deadKnob");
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
        var silent = analyzeSingleProject(dir.resolve("s"), Map.of("demo/App.java", code), Map.of(), false, "silent-exception");
        assertThat(silent.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("interrupt"));

        var erased = analyzeSingleProject(dir.resolve("e"), Map.of("demo/App.java", code), Map.of(), false, "exception-cause-erasure");
        assertThat(erased.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("erases the stack trace"));
    }

    @Test
    void blockingInAsyncReportsCommonPoolAndSkipsVirtualThread(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Thread.sleep"));
    }

    @Test
    void timeInTestReportsSleepAndAssertionClockWhileSkippingFixtureAndPollingLoop(@TempDir Path dir) throws IOException {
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
                "time-in-test"
        );
        assertThat(r.findings())
                .hasSize(2)
                .extracting(Finding.Item::message)
                .anyMatch(m -> m.contains("Thread.sleep"))
                .anyMatch(m -> m.contains("Instant.now"));
    }

    @Test
    void architectureRulesPackageCycleLongFileWideDirectory(@TempDir Path dir) throws IOException {
        var cycle = analyzeSingleProject(dir.resolve("cycle"), Map.of(
                "demo/a/A.java", "package demo.a; import demo.b.B; public class A { B b; }",
                "demo/b/B.java", "package demo.b; import demo.a.A; public class B { A a; }"
        ), Map.of(), false, "package-cycle");
        assertThat(cycle.findings()).hasSize(1);

        var big = new StringBuilder("package demo;\npublic class Big {\n");
        for (var i = 0; i < 820; i++) {
            big.append("    int f").append(i).append(" = ").append(i).append(";\n");
        }
        big.append("}\n");
        var longFile = analyzeSingleProject(dir.resolve("long"), Map.of("demo/Big.java", big.toString()),
                Map.of(), false, "long-file");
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
        var r = analyzeSingleProject(dir, Map.of(
                "reactor/core/scheduler/Scheduler.java", "package reactor.core.scheduler; public interface Scheduler {}",
                "reactor/core/scheduler/Schedulers.java", """
                        package reactor.core.scheduler;
                        public final class Schedulers {
                            public static Scheduler boundedElastic() { return new Scheduler() {}; }
                        }
                        """,
                "reactor/core/publisher/Mono.java", """
                        package reactor.core.publisher;
                        import java.util.concurrent.Callable;
                        import reactor.core.scheduler.Scheduler;
                        public final class Mono<T> {
                            public static <T> Mono<T> fromCallable(Callable<T> c) { return new Mono<>(); }
                            public Mono<T> subscribeOn(Scheduler s) { return this; }
                        }
                        """,
                "demo/Feed.java", """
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
                        """
        ), Map.of(), false, "blocking-in-async");

        assertThat(r.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.message()).contains("Files.readString", "reactor"));
    }

    @Test
    void singleImplAbstractionStaysSilentWhenMockedWithMockito(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Gateway.java", """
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
                                """
                ),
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
                                """
                ),
                false,
                "single-impl-abstraction"
        );
        assertThat(r.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.UnmockedPort");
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
            zos.write("Manifest-Version: 1.0\n".getBytes());
            zos.closeEntry();
        }

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main", dir, dir.resolve("build"),
                false, false, List.of(mainSrc), List.of(), List.of(), List.of(),
                List.of(fakeDaggerJar), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), Set.of(), List.of(), List.of(), List.of());
        var report = Analyzer.analyze(model, Config.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of()).report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .contains("demo.UnreferencedDaggerBean")
                .doesNotContain("demo.SpringScannedBean");
    }

    @Test
    void inertConfigFieldChecksSpringConfigurationPropertiesRecord(@TempDir Path dir) throws IOException {
        var r = analyzeSingleProject(dir, Map.of(
                "org/springframework/boot/context/properties/ConfigurationProperties.java",
                "package org.springframework.boot.context.properties; public @interface ConfigurationProperties { String value(); }",
                "demo/AppProps.java", """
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
                        """
        ), Map.of(), false, "inert-config-field");

        assertThat(r.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.AppProps#deadTimeout");
    }

    @Test
    void corpusPrecisionRegressionGuards(@TempDir Path dir) throws IOException {
        // 1. TYPE_USE @Nullable on array element (`@Nullable String[]`) must NOT fire overwide-contract
        var nullableArr = analyzeSingleProject(dir.resolve("nullable-arr"), Map.of(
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
                        """
        ), Map.of(), false, "overwide-contract");
        assertThat(nullableArr.findings()).isEmpty();

        // 2. Anonymous class + named class = 2 implementations -> single-impl-abstraction stays silent
        var anonImpl = analyzeSingleProject(dir.resolve("anon-impl"), Map.of(
                "demo/App.java", """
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
                        """
        ), Map.of(), false, "single-impl-abstraction");
        assertThat(anonImpl.findings()).isEmpty();

        // 3. Pass-through skips parameter-narrowing overloads and multi-field private delegates
        var ptGuards = analyzeSingleProject(dir.resolve("pt-guards"), Map.of(
                "demo/PassGuards.java", """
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
                        """
        ), Map.of(), false, "pass-through");
        assertThat(ptGuards.findings()).isEmpty();

        // 4. Silent-exception skips observer error callbacks, NoSuchFileException probes, and close() cleanup logs
        var silentGuards = analyzeSingleProject(dir.resolve("silent-guards"), Map.of(
                "demo/SilentGuards.java", """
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
                        """
        ), Map.of(), false, "silent-exception");
        assertThat(silentGuards.findings()).isEmpty();

        // 5. Exception cause erasure skips ignored parse translations, still flags e.getMessage() erasure
        var causeGuards = analyzeSingleProject(dir.resolve("cause-guards"), Map.of(
                "demo/CauseGuards.java", """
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
                        """
        ), Map.of(), false, "exception-cause-erasure");
        assertThat(causeGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badErasure"));

        // 6. Inert-config-field recognizes super-interface polymorphic reads and @Requires property refs
        var cfgGuards = analyzeSingleProject(dir.resolve("cfg-guards"), Map.of(
                "io/micronaut/context/annotation/ConfigurationProperties.java",
                "package io.micronaut.context.annotation; public @interface ConfigurationProperties { String value(); }",
                "io/micronaut/context/annotation/Requires.java",
                "package io.micronaut.context.annotation; public @interface Requires { String property(); String value() default \"\"; }",
                "demo/Cfg.java", """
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
                        """
        ), Map.of(), false, "inert-config-field");
        assertThat(cfgGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.ProviderConfig#deadSetting");

        // 7. JVM cache-line padding fields (`p10..p13`) stay silent in unwired-code
        var padGuards = analyzeSingleProject(dir.resolve("pad-guards"), Map.of(
                "demo/RingBuffer.java", """
                        package demo;
                        public class RingBuffer {
                            protected byte p10, p11, p12, p13;
                            private int deadField;
                            public static void main(String[] args) {
                                System.out.println(new RingBuffer());
                            }
                        }
                        """
        ), Map.of(), false, "unwired-code");
        assertThat(padGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.RingBuffer#deadField");

        // 8. Immutable class UOE stays silent in fake-implementation; plain/TODO UOE still fires
        var immutGuards = analyzeSingleProject(dir.resolve("immut-guards"), Map.of(
                "demo/ImmutableSet.java", """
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
                        """
        ), Map.of(), false, "fake-implementation");
        assertThat(immutGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.RegularService#stub()");

        // 9. CompletableFuture.allOf(...).thenApply(v -> list.stream().map(CompletableFuture::join)) stays silent
        var allOfGuards = analyzeSingleProject(dir.resolve("allof-guards"), Map.of(
                "demo/AllOf.java", """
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
                        """
        ), Map.of(), false, "blocking-in-async");
        assertThat(allOfGuards.findings()).isEmpty();

        // 10. JUnit @MethodSource keeps referenced factory methods alive across inheritance; unreferenced still fires
        var methodSourceGuards = analyzeSingleProject(dir.resolve("method-source-guards"), Map.of(
                "org/junit/jupiter/params/ParameterizedTest.java",
                "package org.junit.jupiter.params; public @interface ParameterizedTest {}",
                "org/junit/jupiter/params/provider/MethodSource.java",
                "package org.junit.jupiter.params.provider; import java.lang.annotation.*; @Retention(RetentionPolicy.RUNTIME) public @interface MethodSource { String[] value() default {}; }",
                "demo/BaseFixture.java", """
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
                        """
        ), Map.of(), false, "unwired-code");
        assertThat(methodSourceGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.BaseFixture#trulyUnused()");

        // 11. Cause-wrapping helper returning Throwable stays silent; String-formatting helper still fires
        var wrapHelperGuards = analyzeSingleProject(dir.resolve("wrap-helper-guards"), Map.of(
                "demo/WrapHelper.java", """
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
                        """
        ), Map.of(), false, "exception-cause-erasure");
        assertThat(wrapHelperGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("badWrap"));

        // 12. Domain try* probe, clone() CloneNotSupportedException, and Files.delete cleanup stay silent;
        // generic try* catching Exception still fires
        var silentDomainGuards = analyzeSingleProject(dir.resolve("silent-domain-guards"), Map.of(
                "demo/SilentDomain.java", """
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
                        """
        ), Map.of(), false, "silent-exception");
        assertThat(silentDomainGuards.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> assertThat(f.key()).contains("tryGenericBad"));

        // 13. time-in-test skips @Timeout tests, lambda callbacks, @Override stubs, and SUT input Instant.now();
        // still flags real flaky Thread.sleep in asserting test and fluent assertThat(x).isBefore(Instant.now())
        var timeGuards = analyzeSingleProject(dir.resolve("time-guards"), Map.of(
                "org/junit/jupiter/api/Test.java",
                "package org.junit.jupiter.api; public @interface Test {}",
                "org/junit/jupiter/api/Timeout.java",
                "package org.junit.jupiter.api; public @interface Timeout { long value(); }",
                "demo/TimeGuardsTest.java", """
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
                        """
        ), Map.of(), false, "time-in-test");
        assertThat(timeGuards.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).containsAnyOf("flakySleep", "flakyWallClockAssertion"))
                .hasSize(2);

        // 14. silent-exception skips structured best-effort log(e), logged fallback, commented empty catch,
        // and anonymous clone(); still flags log(e.getMessage()) without e, printStackTrace(), bare/TODO empty catch,
        // and unlogged silent fallback
        var silentPrecisionGuards = analyzeSingleProject(dir.resolve("silent-precision-guards"), Map.of(
                "demo/SilentPrecision.java", """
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
                        """
        ), Map.of(), false, "silent-exception");
        assertThat(silentPrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .hasSize(5)
                .allSatisfy(k -> assertThat(k).containsAnyOf(
                        "badMessageOnlyLog", "badPrintStackTrace", "badBareEmpty", "badTodoEmpty", "badSilentFallback"
                ));

        // 15. fake-implementation skips bare @Override UOE (optional iterator/sequence contract),
        // still flags @Override UOE("TODO"), @Override empty TODO, and non-@Override bare UOE
        var fakePrecisionGuards = analyzeSingleProject(dir.resolve("fake-precision-guards"), Map.of(
                "demo/FakePrecision.java", """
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
                        """
        ), Map.of(), false, "fake-implementation");
        assertThat(fakePrecisionGuards.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.FakePrecision#limit()",
                        "demo.FakePrecision#sync()",
                        "demo.FakePrecision#ownStub()"
                );

        // 16. exception-cause-erasure skips narrow domain parse translation without e,
        // still flags broad/infra catch (IOException) and message-copying catch without cause
        var causePrecisionGuards = analyzeSingleProject(dir.resolve("cause-precision-guards"), Map.of(
                "demo/CausePrecision.java", """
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
                        """
        ), Map.of(), false, "exception-cause-erasure");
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
                "demo/SpringGuards.java", """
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
                        """
        );
        assertThat(analyzeSingleProject(dir.resolve("spring-pt"), springFiles, Map.of(), false, "pass-through").findings()).isEmpty();
        assertThat(analyzeSingleProject(dir.resolve("spring-cfg"), springFiles, Map.of(), false, "inert-config-field").findings()).isEmpty();
        assertThat(analyzeSingleProject(dir.resolve("spring-uw"), springFiles, Map.of(), false, "unwired-code").findings())
                .noneMatch(f -> f.key().contains("setModel"));
    }
}
