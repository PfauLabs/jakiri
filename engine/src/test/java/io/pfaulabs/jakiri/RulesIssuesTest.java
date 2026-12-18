package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static io.pfaulabs.jakiri.TestModels.unit;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression tests for GitHub issues #28, #36, #37, and #38.
 */
final class RulesIssuesTest {

    // -------------------------------------------------------------------------
    // Issue #28: pass-through flags an interface default method overridden by a subtype
    // -------------------------------------------------------------------------

    @Test
    void passThroughSkipsOverriddenInterfaceDefaultMethod(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Loadable.java", """
                        package demo;
                        public interface Loadable {
                            default void start() { load(); }
                            void load();
                        }
                        """,
                        "demo/EagerCache.java", """
                        package demo;
                        class EagerCache implements Loadable {
                            @Override
                            public void load() { System.out.println("eager"); }
                        }
                        """,
                        "demo/LazyCache.java", """
                        package demo;
                        class LazyCache implements Loadable {
                            @Override
                            public void start() { System.out.println("lazy"); }
                            @Override
                            public void load() { System.out.println("load"); }
                        }
                        """,
                        "demo/Stoppable.java", """
                        package demo;
                        public interface Stoppable {
                            default void stop() { unload(); }
                            void unload();
                        }
                        """,
                        "demo/Plain.java", """
                        package demo;
                        public interface Plain {
                            default void run() { exec(); }
                            void exec();
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) {
                                Loadable a = new EagerCache();
                                Loadable b = new LazyCache();
                                a.start();
                                b.start();
                                Stoppable s = new Stoppable() {
                                    @Override
                                    public void stop() { System.out.println("custom stop"); }
                                    @Override
                                    public void unload() {}
                                };
                                s.stop();
                                Plain p = new Plain() {
                                    @Override
                                    public void exec() { System.out.println("exec"); }
                                };
                                p.run();
                            }
                        }
                        """),
                Map.of(),
                false,
                "pass-through");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.contains("Loadable#start"))
                .noneMatch(k -> k.contains("Stoppable#stop"))
                .anyMatch(k -> k.contains("Plain#run"));
    }

    // -------------------------------------------------------------------------
    // Issue #36: overwide-visibility narrows to private when tests override in anonymous subclass
    // -------------------------------------------------------------------------

    @Test
    void overwideVisibilityDoesNotNarrowToPrivateWhenTestOverridesInAnonymousSubclass(@TempDir Path dir)
            throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        var greeterFile = writeJava(mainSrc, "demo/Greeter.java", """
                package demo;
                public class Greeter {
                    public void greet() {
                        deliver("hello");
                    }
                    public void deliver(String text) {
                        System.out.println(text);
                    }
                }
                """);
        writeJava(mainSrc, "other/App.java", """
                package other;
                import demo.Greeter;
                public class App {
                    public static void main(String[] args) {
                        new Greeter().greet();
                    }
                }
                """);
        writeJava(testSrc, "demo/GreeterTest.java", """
                package demo;
                class GreeterTest {
                    void capturesDelivery() {
                        var g = new Greeter() {
                            @Override
                            public void deliver(String text) {
                                if (text.isEmpty()) throw new AssertionError();
                            }
                        };
                        g.greet();
                    }
                }
                """);

        var model = mainAndTestModel(dir, mainSrc, testSrc);
        var rules = new TreeSet<>(Set.of("overwide-visibility"));
        var report = Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .filteredOn(f -> f.key().contains("Greeter#deliver"))
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.autofix()).isInstanceOf(Finding.NarrowVisibility.class);
                    var nv = (Finding.NarrowVisibility) f.autofix();
                    assertThat(nv.targetVisibility()).isEqualTo(io.pfaulabs.jakiri.semantic.Facts.Visibility.PACKAGE);
                });

        // Applying `jakiri fix` must compile BOTH main and test units without breaking compileTestJava.
        var summary = Fix.run(dir, model, Configuration.EMPTY, rules, null, false, true);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(summary.left().findings()).isEmpty();

        var after = Files.readString(greeterFile);
        assertThat(after).contains("void deliver(String text)").doesNotContain("private void deliver");
    }

    @Test
    void overwideVisibilityStaysSilentWhenCrossPackageTestOverridesInAnonymousSubclass(@TempDir Path dir)
            throws IOException {
        var report = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Greeter.java", """
                        package demo;
                        public class Greeter {
                            public void greet() {
                                deliver("hello");
                            }
                            public void deliver(String text) {
                                System.out.println(text);
                            }
                        }
                        """,
                        "other/App.java", """
                        package other;
                        import demo.Greeter;
                        public class App {
                            public static void main(String[] args) {
                                new Greeter().greet();
                            }
                        }
                        """),
                Map.of("other/GreeterTest.java", """
                        package other;
                        import demo.Greeter;
                        class GreeterTest {
                            void capturesDelivery() {
                                var g = new Greeter() {
                                    @Override
                                    public void deliver(String text) {
                                        if (text.isEmpty()) throw new AssertionError();
                                    }
                                };
                                g.greet();
                            }
                        }
                        """),
                false,
                "overwide-visibility");

        assertThat(report.findings()).noneMatch(f -> f.key().contains("Greeter#deliver"));
    }

    @Test
    void overwideVisibilityDoesNotNarrowToPrivateWhenSameFileAnonymousSubclassOverrides(@TempDir Path dir)
            throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var greeterFile = writeJava(mainSrc, "demo/Greeter.java", """
                package demo;
                public class Greeter {
                    public void greet() {
                        deliver("hello");
                    }
                    public void deliver(String text) {
                        System.out.println(text);
                    }
                    public static Greeter silent() {
                        return new Greeter() {
                            @Override
                            public void deliver(String text) {}
                        };
                    }
                }
                """);
        writeJava(mainSrc, "other/App.java", """
                package other;
                import demo.Greeter;
                public class App {
                    public static void main(String[] args) {
                        Greeter.silent().greet();
                    }
                }
                """);

        var model = TestModels.singleUnitModel(dir);
        var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of("overwide-visibility"), null, false, true);
        assertThat(summary.broken()).isEmpty();
        assertThat(summary.fixedFindings()).isEqualTo(1);
        assertThat(Files.readString(greeterFile))
                .contains("void deliver(String text)")
                .doesNotContain("private void deliver");
    }

    // -------------------------------------------------------------------------
    // Issue #37: single-impl-abstraction with anonymous impl in downstream module
    // -------------------------------------------------------------------------

    @Test
    void singleImplAbstractionSkipsDownstreamAnonymousImplAndNeverPrintsFileLocation(@TempDir Path dir)
            throws IOException {
        var coreSrc = dir.resolve("core/src/main/java");
        var adapterSrc = dir.resolve("adapter/src/main/java");
        var appSrc = dir.resolve("app/src/main/java");

        writeJava(coreSrc, "core/ItemMapper.java", """
                package core;
                public interface ItemMapper {
                    String toDomain(String raw);
                    String toDto(String domain);
                }
                """);
        writeJava(coreSrc, "core/AbstractCodec.java", """
                package core;
                public abstract class AbstractCodec {
                    public abstract String encode(String value);
                    public abstract String decode(String value);
                }
                """);
        writeJava(adapterSrc, "adapter/ItemService.java", """
                package adapter;
                import core.AbstractCodec;
                import core.ItemMapper;
                public class ItemService {
                    private final ItemMapper mapper;
                    private final AbstractCodec codec;
                    public ItemService(ItemMapper mapper, AbstractCodec codec) {
                        this.mapper = mapper;
                        this.codec = codec;
                    }
                    public String roundTrip(String raw) {
                        return codec.decode(codec.encode(mapper.toDto(mapper.toDomain(raw))));
                    }
                }
                """);
        writeJava(appSrc, "app/Main.java", """
                package app;
                import adapter.ItemService;
                import core.AbstractCodec;
                import core.ItemMapper;
                public class Main {
                    public static void main(String[] args) {
                        var service = new ItemService(
                                new ItemMapper() {
                                    @Override public String toDomain(String raw) { return raw.trim(); }
                                    @Override public String toDto(String domain) { return domain.toUpperCase(); }
                                },
                                new AbstractCodec() {
                                    @Override public String encode(String value) { return value; }
                                    @Override public String decode(String value) { return value; }
                                }
                        );
                        System.out.println(service.roundTrip("item"));
                    }
                }
                """);

        var model = new BuildModel(
                dir,
                List.of(
                        unit(":core/main", ":core", "main", false, coreSrc, List.of()),
                        unit(":adapter/main", ":adapter", "main", false, adapterSrc, List.of(":core/main")),
                        unit(":app/main", ":app", "main", false, appSrc, List.of(":core/main", ":adapter/main"))),
                Set.of(),
                List.of(),
                List.of());

        var report = Analyzer.analyze(
                        model,
                        Configuration.EMPTY,
                        new TreeSet<>(Set.of("single-impl-abstraction")),
                        null,
                        Map.of(),
                        Set.of())
                .report();

        assertThat(report.findings()).isEmpty();
        assertThat(TextRenderer.render(report, dir, false, false))
                .doesNotContain("<anonymous>")
                .doesNotContain("java:");
    }

    // -------------------------------------------------------------------------
    // Issue #38: unwired-code with reflectively queried @Retention(RUNTIME) annotation
    // -------------------------------------------------------------------------

    @Test
    void unwiredCodeKeepsMethodsWithReflectivelyQueriedRuntimeAnnotationAlive(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Action.java", """
                        package demo;
                        import java.lang.annotation.ElementType;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        import java.lang.annotation.Target;
                        @Retention(RetentionPolicy.RUNTIME)
                        @Target(ElementType.METHOD)
                        @interface Action {
                            String value();
                        }
                        """,
                        "demo/Formatter.java", """
                        package demo;
                        class Formatter {
                            String format(String s) { return "[" + s + "]"; }
                        }
                        """,
                        "demo/Greeter.java", """
                        package demo;
                        class Greeter {
                            private final Formatter formatter = new Formatter();
                            @Action("hello")
                            public String hello(String name) { return formatter.format("Hello " + name); }
                            @Action("bye")
                            public String bye(String name) { return formatter.format("Bye " + name); }
                            String deadHelper() { return "unused"; }
                        }
                        """,
                        "demo/DeadGreeter.java", """
                        package demo;
                        class DeadGreeter {
                            @Action("ghost")
                            public String ghost(String name) { return name; }
                        }
                        """,
                        "demo/Dispatcher.java", """
                        package demo;
                        class Dispatcher {
                            String dispatch(Object target, String cmd, String arg) throws Exception {
                                for (var m : target.getClass().getDeclaredMethods()) {
                                    if (m.isAnnotationPresent(Action.class)) {
                                        var ann = m.getAnnotation(Action.class);
                                        if (ann != null && ann.value().equals(cmd)) {
                                            return (String) m.invoke(target, arg);
                                        }
                                    }
                                }
                                return null;
                            }
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) throws Exception {
                                System.out.println(new Dispatcher().dispatch(new Greeter(), "hello", "world"));
                            }
                        }
                        """),
                Map.of(),
                false,
                "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.contains("Greeter#hello"))
                .noneMatch(k -> k.contains("Greeter#bye"))
                .noneMatch(k -> k.contains("Formatter"))
                .anyMatch(k -> k.contains("Greeter#deadHelper"))
                .anyMatch(k -> k.equals("demo.DeadGreeter"));
    }

    @Test
    void unwiredCodeStillFlagsDeadMethodsWithUnqueriedOrNonRuntimeProjectAnnotations(@TempDir Path dir)
            throws IOException {
        var report = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/UnqueriedAction.java", """
                        package demo;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        @Retention(RetentionPolicy.RUNTIME)
                        @interface UnqueriedAction {}
                        """,
                        "demo/ClassRetainedAction.java", """
                        package demo;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        @Retention(RetentionPolicy.CLASS)
                        @interface ClassRetainedAction {}
                        """,
                        "demo/DeadQueriedAction.java", """
                        package demo;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        @Retention(RetentionPolicy.RUNTIME)
                        @interface DeadQueriedAction {}
                        """,
                        "demo/Greeter.java", """
                        package demo;
                        class Greeter {
                            void live() { System.out.println("ok"); }
                            @UnqueriedAction
                            void unqueried() {}
                            @ClassRetainedAction
                            void classRetained() {}
                            @DeadQueriedAction
                            void deadQueried() {}
                        }
                        """,
                        "demo/DeadDispatcher.java", """
                        package demo;
                        class DeadDispatcher {
                            void dispatch(Object target) {
                                for (var m : target.getClass().getDeclaredMethods()) {
                                    if (m.isAnnotationPresent(DeadQueriedAction.class)) {
                                        System.out.println(m.getName());
                                    }
                                }
                            }
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) {
                                var g = new Greeter();
                                g.live();
                                for (var m : g.getClass().getDeclaredMethods()) {
                                    if (m.getDeclaredAnnotation(ClassRetainedAction.class) != null) {
                                        System.out.println(m.getName());
                                    }
                                }
                            }
                        }
                        """),
                Map.of(),
                false,
                "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .anyMatch(k -> k.contains("Greeter#unqueried"))
                .anyMatch(k -> k.contains("Greeter#classRetained"))
                .anyMatch(k -> k.contains("Greeter#deadQueried"));
    }

    @Test
    void unwiredCodeKeepsMetaAnnotatedAndClassQueriedRuntimeAnnotationsAlive(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(
                dir,
                Map.of(
                        "demo/Action.java", """
                        package demo;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        @Retention(RetentionPolicy.RUNTIME)
                        @interface Action {}
                        """,
                        "demo/GreetingAction.java", """
                        package demo;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        @Retention(RetentionPolicy.RUNTIME)
                        @Action
                        @interface GreetingAction {}
                        """,
                        "demo/Plugin.java", """
                        package demo;
                        import java.lang.annotation.ElementType;
                        import java.lang.annotation.Retention;
                        import java.lang.annotation.RetentionPolicy;
                        import java.lang.annotation.Target;
                        @Retention(RetentionPolicy.RUNTIME)
                        @Target(ElementType.TYPE)
                        @interface Plugin {}
                        """,
                        "demo/MyPlugin.java", """
                        package demo;
                        @Plugin
                        class MyPlugin {
                            MyPlugin() {}
                            @GreetingAction
                            void onStart() { System.out.println("started"); }
                            void neverCalled() {}
                        }
                        """,
                        "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) throws Exception {
                                inspect(Object.class);
                            }
                            static void inspect(Class<?> cls) throws Exception {
                                if (cls.isAnnotationPresent(Plugin.class)) {
                                    var inst = cls.getDeclaredConstructor().newInstance();
                                    for (var m : cls.getDeclaredMethods()) {
                                        if (m.getDeclaredAnnotation(Action.class) != null) {
                                            m.invoke(inst);
                                        }
                                    }
                                }
                            }
                        }
                        """),
                Map.of(),
                false,
                "unwired-code");

        var keys = report.findings().stream().map(Finding.Item::key).toList();
        assertThat(keys)
                .noneMatch(k -> k.equals("demo.MyPlugin"))
                .noneMatch(k -> k.contains("MyPlugin#<init>"))
                .noneMatch(k -> k.contains("MyPlugin#onStart"))
                .anyMatch(k -> k.contains("MyPlugin#neverCalled"));
    }

    private static Path writeJava(Path srcRoot, String relPath, String content) throws IOException {
        var p = srcRoot.resolve(relPath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
        return p;
    }

    private static BuildModel mainAndTestModel(Path dir, Path mainSrc, Path testSrc) {
        return new BuildModel(
                dir,
                List.of(
                        unit(":/main", ":", "main", false, mainSrc, List.of()),
                        unit(":/test", ":", "test", true, testSrc, List.of(":/main"))),
                Set.of(),
                List.of(),
                List.of());
    }
}
