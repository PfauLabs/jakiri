package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class InjectedMethodsRuleTest {

    @Test
    void flagsIssue69BoundMethodRefsEvenWhenTestsPassCustomLambdas(@TempDir Path dir) throws Exception {
        var report = TestModels.analyzeSingleProject(
                dir, Map.of("demo/Main.java", """
                        package demo;

                        import java.util.List;
                        import java.util.concurrent.CompletableFuture;
                        import java.util.function.BooleanSupplier;
                        import java.util.function.Function;
                        import java.util.function.LongSupplier;

                        public final class Main {
                            record Batch(List<String> events, long sentAt) {}

                            static final class CoreLink {
                                private final String address;
                                CoreLink(String address) { this.address = address; }
                                boolean ready() { return !address.isEmpty(); }
                                CompletableFuture<Boolean> send(Batch batch) {
                                    return CompletableFuture.completedFuture(!batch.events().isEmpty());
                                }
                            }

                            static final class Shipper {
                                private final BooleanSupplier ready;
                                private final Function<Batch, CompletableFuture<Boolean>> send;
                                private final LongSupplier now;

                                Shipper(BooleanSupplier ready, Function<Batch, CompletableFuture<Boolean>> send, LongSupplier now) {
                                    this.ready = ready;
                                    this.send = send;
                                    this.now = now;
                                }

                                void ship(List<String> events) {
                                    if (!ready.getAsBoolean()) return;
                                    send.apply(new Batch(events, now.getAsLong())).join();
                                }
                            }

                            public static void main(String[] args) {
                                CoreLink link = new CoreLink("core:2107");
                                new Shipper(link::ready, link::send, System::currentTimeMillis).ship(List.of("hit"));
                            }
                        }
                        """), Map.of("demo/ShipperTest.java", """
                        package demo;

                        import java.util.List;
                        import java.util.concurrent.CompletableFuture;

                        class ShipperTest {
                            void test() {
                                new Main.Shipper(() -> true, b -> CompletableFuture.completedFuture(true), () -> 42L)
                                        .ship(List.of("x"));
                            }
                        }
                        """), false, "injected-methods");

        assertThat(report.findings()).hasSize(1);
        var f = report.findings().getFirst();
        assertThat(f.rule().name()).isEqualTo("injected-methods");
        assertThat(f.message()).contains("Shipper", "demo.Main.CoreLink", "`ready`", "`send`");
        assertThat(f.message()).doesNotContain("now");
        assertThat(f.fix()).contains("inject `CoreLink` directly into `Shipper`");
        assertThat(f.evidence()).anyMatch(e -> e.contains("bound methods: `ready`, `send`"));
    }

    @Test
    void flagsForwardingLambdasAndFieldReceiversAcrossMultipleProductionSites(@TempDir Path dir) throws Exception {
        var report =
                TestModels.analyzeSingleProject(dir, Map.of("demo/App.java", """
                        package demo;

                        import java.util.function.BooleanSupplier;
                        import java.util.function.Consumer;

                        public final class App {
                            static final class Db {
                                boolean connected() { return true; }
                                void write(String row) { System.out.println(row); }
                            }

                            static final class Worker {
                                private final BooleanSupplier connected;
                                private final Consumer<String> write;

                                Worker(BooleanSupplier connected, Consumer<String> write) {
                                    this.connected = connected;
                                    this.write = write;
                                }

                                void run(String row) {
                                    if (connected.getAsBoolean()) write.accept(row);
                                }
                            }

                            private final Db db = new Db();

                            Worker makeFromField() {
                                return new Worker(() -> this.db.connected(), row -> { db.write(row); });
                            }

                            static Worker makeFromLocal(Db other) {
                                return new Worker(other::connected, row -> other.write(row));
                            }
                        }
                        """), Map.of(), false, "injected-methods");

        assertThat(report.findings()).hasSize(1);
        var f = report.findings().getFirst();
        assertThat(f.message()).contains("Worker", "demo.App.Db", "`connected`", "`write`");
        assertThat(f.evidence()).anyMatch(e -> e.contains("2 production call sites"));
    }

    @Test
    void crossModuleCollaboratorSuggestsExtractingNarrowInterface(@TempDir Path dir) throws Exception {
        var domainSrc = dir.resolve("domain/src/main/java");
        var infraSrc = dir.resolve("infra/src/main/java");
        TestModels.writeSources(domainSrc, Map.of("demo/domain/Shipper.java", """
                package demo.domain;

                import java.util.function.BooleanSupplier;
                import java.util.function.Consumer;

                public final class Shipper {
                    private final BooleanSupplier ready;
                    private final Consumer<String> send;

                    public Shipper(BooleanSupplier ready, Consumer<String> send) {
                        this.ready = ready;
                        this.send = send;
                    }

                    public void ship(String msg) {
                        if (ready.getAsBoolean()) send.accept(msg);
                    }
                }
                """));
        TestModels.writeSources(infraSrc, Map.of("demo/infra/InfraApp.java", """
                package demo.infra;

                import demo.domain.Shipper;

                public final class InfraApp {
                    static final class HttpLink {
                        boolean isUp() { return true; }
                        void post(String body) { System.out.println(body); }
                    }

                    public static void main(String[] args) {
                        var link = new HttpLink();
                        new Shipper(link::isUp, link::post).ship("ping");
                    }
                }
                """));
        var domainUnit = TestModels.unitBuilder(":domain", "main")
                .javaDirs(List.of(domainSrc))
                .build();
        var infraUnit = TestModels.unitBuilder(":infra", "main")
                .javaDirs(List.of(infraSrc))
                .dependencies(List.of(":domain/main"))
                .build();
        var model = new BuildModel(
                dir, List.of(domainUnit, infraUnit), Set.of(), List.of("demo.infra.InfraApp"), List.of());

        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("injected-methods"), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings()).hasSize(1);
        assertThat(report.findings().getFirst().fix()).contains("extract a narrow interface in `:domain`", "HttpLink");
    }

    @Test
    void staysSilentOnSingleCallbackDifferentReceiversVaryingStrategiesCurriedLambdasRecordsAndTestOnly(
            @TempDir Path dir) throws Exception {
        var report = TestModels.analyzeSingleProject(
                dir, Map.of("demo/Clean.java", """
                        package demo;

                        import java.util.function.BiFunction;
                        import java.util.function.BooleanSupplier;
                        import java.util.function.Consumer;
                        import java.util.function.IntSupplier;

                        public final class Clean {
                            static final class Box {
                                int size() { return 1; }
                                boolean ready() { return true; }
                                void send(String s) { System.out.println(s); }
                                void sendWithFlag(String s, boolean urgent) { System.out.println(s + urgent); }
                            }

                            // 1. Single callback parameter -> silent
                            static final class SingleCallback {
                                private final Consumer<String> onEvent;
                                SingleCallback(Consumer<String> onEvent) { this.onEvent = onEvent; }
                                void fire(String s) { onEvent.accept(s); }
                            }

                            // 2. Two methods of DIFFERENT instances -> silent
                            static final class Diff {
                                private final IntSupplier leftSize;
                                private final IntSupplier rightSize;
                                Diff(IntSupplier leftSize, IntSupplier rightSize) {
                                    this.leftSize = leftSize;
                                    this.rightSize = rightSize;
                                }
                                int delta() { return leftSize.getAsInt() - rightSize.getAsInt(); }
                            }

                            // 3. One call site binds same receiver, another passes independent behavior -> silent
                            static final class Strategy {
                                private final BooleanSupplier check;
                                private final Consumer<String> action;
                                Strategy(BooleanSupplier check, Consumer<String> action) {
                                    this.check = check;
                                    this.action = action;
                                }
                                void run(String s) { if (check.getAsBoolean()) action.accept(s); }
                            }

                            // 4. Curried lambda adding constant argument -> silent
                            static final class Curried {
                                private final BooleanSupplier ready;
                                private final Consumer<String> sendUrgent;
                                Curried(BooleanSupplier ready, Consumer<String> sendUrgent) {
                                    this.ready = ready;
                                    this.sendUrgent = sendUrgent;
                                }
                                void run(String s) { if (ready.getAsBoolean()) sendUrgent.accept(s); }
                            }

                            // 5. Record value carrier -> silent
                            record CallbackPair(BooleanSupplier ready, Consumer<String> send) {}

                            // 6. Constructor referenced via ::new -> silent
                            static final class FactoryTarget {
                                final BooleanSupplier a;
                                final Consumer<String> b;
                                FactoryTarget(BooleanSupplier a, Consumer<String> b) { this.a = a; this.b = b; }
                            }

                            // 7. Instantiated only from tests -> silent
                            static final class TestOnlyTarget {
                                final BooleanSupplier a;
                                final Consumer<String> b;
                                TestOnlyTarget(BooleanSupplier a, Consumer<String> b) { this.a = a; this.b = b; }
                            }

                            // 8. Explicitly suppressed -> silent
                            static final class Suppressed {
                                final BooleanSupplier a;
                                final Consumer<String> b;
                                // jakiri-ignore[injected-methods]: intentional seam
                                Suppressed(BooleanSupplier a, Consumer<String> b) { this.a = a; this.b = b; }
                            }

                            public static void main(String[] args) {
                                var left = new Box();
                                var right = new Box();
                                new SingleCallback(left::send).fire("a");
                                System.out.println(new Diff(left::size, right::size).delta());
                                new Strategy(left::ready, left::send).run("a");
                                new Strategy(() -> true, System.out::println).run("b");
                                new Curried(left::ready, s -> left.sendWithFlag(s, true)).run("c");
                                System.out.println(new CallbackPair(left::ready, left::send));
                                BiFunction<BooleanSupplier, Consumer<String>, FactoryTarget> factory = FactoryTarget::new;
                                System.out.println(factory.apply(left::ready, left::send));
                                System.out.println(new Suppressed(left::ready, left::send));
                            }
                        }
                        """), Map.of("demo/CleanTest.java", """
                        package demo;

                        class CleanTest {
                            void testOnly() {
                                var box = new Clean.Box();
                                System.out.println(new Clean.TestOnlyTarget(box::ready, box::send));
                            }
                        }
                        """), false, "injected-methods");

        assertThat(report.findings()).isEmpty();
    }
}
