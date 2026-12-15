package io.github.onemorelint.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WaveTwoRulesTest {

    private static Finding.Report analyze(
            Path root,
            Map<String, String> mainFiles,
            Map<String, String> testFiles,
            boolean isLibrary,
            String rule
    ) throws IOException {
        var mainSrc = root.resolve("src/main/java");
        for (var e : mainFiles.entrySet()) {
            var p = mainSrc.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        var units = new java.util.ArrayList<BuildModel.UnitModel>();
        units.add(new BuildModel.UnitModel(
                ":/main", ":", "main", root, root.resolve("build"),
                false, isLibrary, List.of(mainSrc), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of(), 21, null
        ));
        if (!testFiles.isEmpty()) {
            var testSrc = root.resolve("src/test/java");
            for (var e : testFiles.entrySet()) {
                var p = testSrc.resolve(e.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, e.getValue());
            }
            units.add(new BuildModel.UnitModel(
                    ":/test", ":", "test", root, root.resolve("build"),
                    true, false, List.of(testSrc), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(":/main"), 21, "21", "21", "UTF-8", List.of(), 21, null
            ));
        }
        var model = new BuildModel(root, units, Set.of(), Set.of(), List.of(), List.of(), List.of());
        return Analyzer.analyze(model, Config.EMPTY, Set.of(rule), null, Map.of(), Set.of()).report();
    }

    @Nested
    class SemanticClone {
        @Test
        void flagsAlphaEquivalentCloneAcrossFiles(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "billing/PriceFormatter.java", """
                            package billing;
                            public class PriceFormatter {
                                public static String formatPrice(int cents, String unit) {
                                    var whole = cents / 100;
                                    var rem = Math.abs(cents % 100);
                                    var pad = rem < 10 ? "0" + rem : String.valueOf(rem);
                                    return whole + "." + pad + " " + unit;
                                }
                            }
                            """,
                    "cart/CartHelper.java", """
                            package cart;
                            public class CartHelper {
                                static String showTotal(int amount, String currency) {
                                    var major = amount / 100;
                                    var minor = Math.abs(amount % 100);
                                    var frac = minor < 10 ? "0" + minor : String.valueOf(minor);
                                    return major + "." + frac + " " + currency;
                                }
                                public static void main(String[] args) {
                                    System.out.println(billing.PriceFormatter.formatPrice(105, "USD"));
                                    System.out.println(showTotal(205, "EUR"));
                                }
                            }
                            """
            ), Map.of(), false, "semantic-clone");

            assertThat(r.findings())
                    .hasSize(1)
                    .first()
                    .satisfies(f -> {
                        assertThat(f.key()).startsWith("cart.CartHelper#showTotal");
                        assertThat(f.message()).contains("billing.PriceFormatter.formatPrice");
                    });
        }

        @Test
        void staysSilentOnDifferentCalleesUnaryDiffAndSmallMethods(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/Ops.java", """
                            package demo;
                            public class Ops {
                                static int helperA(int x) { return x + 1; }
                                static int helperB(int x) { return x + 2; }
                                static int callA(int a) {
                                    var t = helperA(a);
                                    var u = t * 2;
                                    return u + 3;
                                }
                                static int callB(int b) {
                                    var t = helperB(b);
                                    var u = t * 2;
                                    return u + 3;
                                }
                                static int pos(int a) {
                                    var x = +a;
                                    var y = x * 2;
                                    var z = y + 1;
                                    return z;
                                }
                                static int neg(int b) {
                                    var x = -b;
                                    var y = x * 2;
                                    var z = y + 1;
                                    return z;
                                }
                                static int tiny1(int a) { return a + 1; }
                                static int tiny2(int b) { return b + 1; }
                                public static void main(String[] args) {
                                    System.out.println(callA(1) + callB(2) + pos(3) + neg(4) + tiny1(5) + tiny2(6));
                                }
                            }
                            """
            ), Map.of(), false, "semantic-clone");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class PassThroughLayer {
        @Test
        void flagsHollowDelegateClassOverProjectDependency(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/UserRepo.java", """
                            package demo;
                            class UserRepo {
                                String find(long id) { return "u" + id; }
                                void save(String name) {}
                                void remove(long id) {}
                            }
                            """,
                    "demo/UserService.java", """
                            package demo;
                            class UserService {
                                private final UserRepo repo;
                                UserService(UserRepo repo) { this.repo = repo; }
                                String find(long id) { return repo.find(id); }
                                void save(String name) { repo.save(name); }
                                void remove(long id) { repo.remove(id); }
                                public static void main(String[] args) {
                                    var s = new UserService(new UserRepo());
                                    s.find(1L);
                                    s.save("a");
                                    s.remove(1L);
                                }
                            }
                            """
            ), Map.of(), false, "pass-through-layer");

            assertThat(r.findings())
                    .hasSize(1)
                    .first()
                    .satisfies(f -> assertThat(f.key()).isEqualTo("demo.UserService"));
        }

        @Test
        void staysSilentForInterfaceAdapterExternalWrapperDecoratedAndGenericSpecialization(@TempDir Path dir)
                throws IOException {
            var r = analyze(dir, Map.of(
                    "org/springframework/stereotype/Service.java", """
                            package org.springframework.stereotype;
                            import java.lang.annotation.*;
                            @Retention(RetentionPolicy.RUNTIME)
                            public @interface Service {}
                            """,
                    "demo/Cases.java", """
                            package demo;
                            import java.util.ArrayList;
                            import java.util.List;
                            import org.springframework.stereotype.Service;

                            interface Port { String a(); String b(); String c(); }
                            class Repo {
                                String a() { return "a"; }
                                String b() { return "b"; }
                                String c() { return "c"; }
                            }
                            class GenericRepo<T> {
                                T get(int i) { return null; }
                                void add(T x) {}
                                int size() { return 0; }
                            }
                            // 1. Interface adapter -> silent
                            class Adapter implements Port {
                                private final Repo repo = new Repo();
                                @Override public String a() { return repo.a(); }
                                @Override public String b() { return repo.b(); }
                                @Override public String c() { return repo.c(); }
                            }
                            // 2. External JDK wrapper -> silent
                            class ExternalBag {
                                private final List<String> list = new ArrayList<>();
                                boolean add(String x) { return list.add(x); }
                                boolean remove(Object x) { return list.remove(x); }
                                int size() { return list.size(); }
                            }
                            // 3. Framework-decorated class -> silent
                            @Service
                            class SpringBean {
                                private final Repo repo = new Repo();
                                String a() { return repo.a(); }
                                String b() { return repo.b(); }
                                String c() { return repo.c(); }
                            }
                            // 4. Generic specialization -> silent
                            class StringRepo {
                                private final GenericRepo<String> repo = new GenericRepo<>();
                                String get(int i) { return repo.get(i); }
                                void add(String x) { repo.add(x); }
                                int size() { return repo.size(); }
                            }
                            // 5. Below 70% threshold (2 of 4 forward) -> silent
                            class MixedService {
                                private final Repo repo = new Repo();
                                String a() { return repo.a(); }
                                String b() { return repo.b(); }
                                String c() { return repo.c().toUpperCase(); }
                                String d() { return "real"; }
                            }
                            public class Cases {
                                public static void main(String[] args) {
                                    Port p = new Adapter();
                                    p.a(); p.b(); p.c();
                                    var bag = new ExternalBag();
                                    bag.add("x"); bag.remove("x"); bag.size();
                                    var sb = new SpringBean();
                                    sb.a(); sb.b(); sb.c();
                                    var sr = new StringRepo();
                                    sr.add("x"); sr.get(0); sr.size();
                                    var ms = new MixedService();
                                    ms.a(); ms.b(); ms.c(); ms.d();
                                }
                            }
                            """
            ), Map.of(), false, "pass-through-layer");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class UnusedContractMember {
        @Test
        void flagsUnusedInterfaceMemberAndCompletelyUnusedInterface(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/App.java", """
                            package demo;
                            interface Store {
                                void save(String v);
                                void flush();
                            }
                            class DiskStore implements Store {
                                @Override public void save(String v) {}
                                @Override public void flush() {}
                            }
                            interface Plugin {
                                void start();
                                void stop();
                            }
                            class MetricsPlugin implements Plugin {
                                @Override public void start() {}
                                @Override public void stop() {}
                            }
                            public class App {
                                public static void main(String[] args) {
                                    DiskStore ds = new DiskStore();
                                    Store s = ds;
                                    s.save("x");
                                    ds.flush(); // only called on concrete class, never through Store

                                    MetricsPlugin mp = new MetricsPlugin();
                                    mp.start();
                                    mp.stop();
                                }
                            }
                            """
            ), Map.of(), false, "unused-contract-member");

            assertThat(r.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.Store#flush()", "demo.Plugin");
        }

        @Test
        void staysSilentWhenCalledViaMethodRefOrExternalSuperInterface(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/Clean.java", """
                            package demo;
                            import java.util.List;
                            interface Named extends AutoCloseable {
                                String name();
                                @Override void close();
                            }
                            class Item implements Named {
                                @Override public String name() { return "ok"; }
                                @Override public void close() {}
                            }
                            public class Clean {
                                public static void main(String[] args) {
                                    List<Named> items = List.of(new Item());
                                    items.stream().map(Named::name).forEach(System.out::println);
                                }
                            }
                            """
            ), Map.of(), false, "unused-contract-member");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class StringlyMatchedException {
        @Test
        void flagsCatchMatchingReachableProjectThrowAcrossHops(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/SessionClient.java", """
                            package demo;
                            class SessionClient {
                                void open(String user) {
                                    checkQuota(user);
                                }
                                private void checkQuota(String user) {
                                    throw new IllegalStateException("rate limited for " + user);
                                }
                            }
                            """,
                    "demo/Handler.java", """
                            package demo;
                            public class Handler {
                                static String handle(SessionClient client, String user) {
                                    try {
                                        client.open(user);
                                        return "ok";
                                    } catch (IllegalStateException e) {
                                        var msg = e.getMessage();
                                        if (msg != null && msg.contains("rate limited")) {
                                            return "retry";
                                        }
                                        throw e;
                                    }
                                }
                                public static void main(String[] args) {
                                    handle(new SessionClient(), "alice");
                                }
                            }
                            """
            ), Map.of(), false, "stringly-matched-exception");

            assertThat(r.findings())
                    .hasSize(1)
                    .first()
                    .satisfies(f -> {
                        assertThat(f.message()).contains("rate limited", "contains", "SessionClient.checkQuota");
                        assertThat(f.evidence()).anyMatch(e -> e.contains("SessionClient.java"));
                    });
        }

        @Test
        void staysSilentForExternalErrorsLoggingOnlyAndTests(@TempDir Path dir) throws IOException {
            var r = analyze(
                    dir,
                    Map.of(
                            "demo/Safe.java", """
                                    package demo;
                                    public class Safe {
                                        static int parse(String raw) {
                                            try {
                                                return Integer.parseInt(raw);
                                            } catch (NumberFormatException e) {
                                                // External JDK error, no matching project throw -> silent
                                                if (e.getMessage() != null && e.getMessage().contains("For input string")) {
                                                    return -1;
                                                }
                                                throw e;
                                            }
                                        }
                                        static void logOnly() {
                                            try {
                                                boom();
                                            } catch (IllegalStateException e) {
                                                System.err.println(e.getMessage());
                                            }
                                        }
                                        static void boom() {
                                            throw new IllegalStateException("boom");
                                        }
                                        public static void main(String[] args) {
                                            parse("x");
                                            logOnly();
                                        }
                                    }
                                    """
                    ),
                    Map.of(
                            "demo/SafeTest.java", """
                                    package demo;
                                    class SafeTest {
                                        void testBoom() {
                                            try {
                                                Safe.boom();
                                            } catch (IllegalStateException e) {
                                                if (!e.getMessage().contains("boom")) throw new AssertionError();
                                            }
                                        }
                                    }
                                    """
                    ),
                    false,
                    "stringly-matched-exception"
            );

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class OverwideVisibility {
        @Test
        void flagsPublicDeclarationsOnlyUsedInSameClassOrSamePackage(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/InternalHelper.java", """
                            package demo;
                            public class InternalHelper {
                                public static int compute(int x) {
                                    return scale(x);
                                }
                                public static int scale(int x) {
                                    return x * 2;
                                }
                            }
                            """,
                    "demo/App.java", """
                            package demo;
                            import other.CrossPkg;
                            public class App {
                                public static void main(String[] args) {
                                    System.out.println(InternalHelper.compute(3) + CrossPkg.expose().value());
                                }
                            }
                            """,
                    "other/CrossPkg.java", """
                            package other;
                            public class CrossPkg {
                                public static ReturnedDto expose() { return new ReturnedDto(); }
                            }
                            """,
                    "other/ReturnedDto.java", """
                            package other;
                            public class ReturnedDto {
                                public int value() { return 42; }
                            }
                            """
            ), Map.of(), false, "overwide-visibility");

            assertThat(r.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder(
                            "demo.InternalHelper",
                            "demo.InternalHelper#compute(int)",
                            "demo.InternalHelper#scale(int)"
                    );
            assertThat(r.findings())
                    .filteredOn(f -> f.key().equals("demo.InternalHelper#scale(int)"))
                    .first()
                    .satisfies(f -> assertThat(f.fix()).contains("`private`"));
            assertThat(r.findings())
                    .filteredOn(f -> f.key().equals("demo.InternalHelper"))
                    .first()
                    .satisfies(f -> assertThat(f.fix()).contains("package-private"));
        }

        @Test
        void staysSilentForPublishedLibraryApi(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "demo/PublicLib.java", """
                            package demo;
                            public class PublicLib {
                                public static int compute(int x) { return helper(x); }
                                public static int helper(int x) { return x + 1; }
                            }
                            """
            ), Map.of(), true, "overwide-visibility");

            assertThat(r.findings()).isEmpty();
        }

        @Test
        void staysSilentForRecordComponentsAndNestedEnumsChainedAcrossPackages(@TempDir Path dir) throws IOException {
            var r = analyze(dir, Map.of(
                    "model/Facts.java", """
                            package model;
                            public final class Facts {
                                public enum Mode { FAST, SAFE }
                                public record Detail(boolean flag, Mode mode) {}
                                public record Item(Detail detail) {}
                            }
                            """,
                    "app/Consumer.java", """
                            package app;
                            import model.Facts;
                            public class Consumer {
                                public static void main(String[] args) {
                                    var item = new Facts.Item(new Facts.Detail(true, Facts.Mode.FAST));
                                    System.out.println(item.detail().flag() + ":" + item.detail().mode().name());
                                }
                            }
                            """
            ), Map.of(), false, "overwide-visibility");

            assertThat(r.findings()).isEmpty();
        }
    }
}
