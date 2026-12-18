package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MixedLanguageBytecodeTest {
    private static final String NOTIFIER_JAVA = """
            package demo.bridge;
            @FunctionalInterface
            public interface Notifier {
                void send(String message);
            }
            """;
    private static final String CONSOLE_NOTIFIER_JAVA = """
            package demo.bridge;
            public final class ConsoleNotifier implements Notifier {
                @Override
                public void send(String message) {
                    System.out.println(message);
                }
            }
            """;

    @Test
    void issue7MixedBuildCallerThroughInterfaceProducesZeroFalsePositives(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                Map.of(
                        "demo/bridge/Notifier.java",
                        NOTIFIER_JAVA,
                        "demo/bridge/ConsoleNotifier.java",
                        CONSOLE_NOTIFIER_JAVA),
                Map.of("demo/app/App.kt", """
                        package demo.app
                        import demo.bridge.ConsoleNotifier
                        import demo.bridge.Notifier
                        fun main() {
                            val notifier: Notifier = ConsoleNotifier()
                            notifier.send("hello")
                            val noop = Notifier { }
                            noop.send("bye")
                        }
                        """),
                Map.of("demo/app/AppKt.java", """
                        package demo.app;
                        import demo.bridge.ConsoleNotifier;
                        import demo.bridge.Notifier;
                        public final class AppKt {
                            public static void main(String[] args) {
                                Notifier notifier = new ConsoleNotifier();
                                notifier.send("hello");
                                Notifier noop = msg -> {};
                                noop.send("bye");
                            }
                        }
                        """),
                Set.of("unused-contract-member", "single-impl-abstraction", "overwide-visibility", "unwired-code"));

        assertThat(report.findings()).isEmpty();
    }

    @Test
    void catchesUnusedSiblingMethodWhileRecognizingBytecodeCalledMethod(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                Map.of(
                        "demo/bridge/Notifier.java", """
                                package demo.bridge;
                                public interface Notifier {
                                    void send(String message);
                                    void unusedMethod();
                                }
                                """,
                        "demo/bridge/ConsoleNotifier.java", """
                                package demo.bridge;
                                public final class ConsoleNotifier implements Notifier {
                                    @Override public void send(String message) { System.out.println(message); }
                                    @Override public void unusedMethod() {}
                                }
                                """),
                Map.of(),
                Map.of("demo/app/AppKt.java", """
                        package demo.app;
                        import demo.bridge.ConsoleNotifier;
                        import demo.bridge.Notifier;
                        public final class AppKt {
                            public static void run() {
                                Notifier n = new ConsoleNotifier();
                                n.send("hello");
                            }
                        }
                        """),
                Set.of("unused-contract-member"));

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.bridge.Notifier#unusedMethod()");
    }

    @Test
    void conservativeFallbackSkipsInterfaceMentionedInUncompiledNonJavaSources(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                Map.of(
                        "demo/bridge/Notifier.java",
                        NOTIFIER_JAVA,
                        "demo/bridge/ConsoleNotifier.java",
                        CONSOLE_NOTIFIER_JAVA),
                Map.of("demo/app/App.kt", """
                        package demo.app
                        import demo.bridge.ConsoleNotifier
                        import demo.bridge.Notifier
                        fun main() {
                            val notifier: Notifier = ConsoleNotifier()
                            notifier.send("hello")
                        }
                        """),
                Map.of(), // uncompiled mixed build -> empty otherClassesDirs
                Set.of("unused-contract-member"));

        assertThat(report.findings()).isEmpty();
    }

    @Test
    void respectsBytecodeFieldReadsConfigAccessorsAndImplementors(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                Map.of(
                        "org/springframework/boot/context/properties/ConfigurationProperties.java", """
                                package org.springframework.boot.context.properties;
                                public @interface ConfigurationProperties { String value(); }
                                """,
                        "demo/bridge/BridgeProps.java", """
                                package demo.bridge;
                                import org.springframework.boot.context.properties.ConfigurationProperties;
                                @ConfigurationProperties("bridge")
                                public record BridgeProps(String usedByKotlin, int deadTimeout) {}
                                """,
                        "demo/bridge/BridgeState.java", """
                                package demo.bridge;
                                public final class BridgeState {
                                    public int readByKotlin;
                                    private int neverRead;
                                    public void record(int v) {
                                        this.readByKotlin = v;
                                        this.neverRead = v;
                                    }
                                }
                                """,
                        "demo/bridge/MultiPort.java", """
                                package demo.bridge;
                                public interface MultiPort {
                                    void a();
                                    void b();
                                }
                                """,
                        "demo/bridge/JavaPort.java", """
                                package demo.bridge;
                                public final class JavaPort implements MultiPort {
                                    @Override public void a() {}
                                    @Override public void b() {}
                                }
                                """),
                Map.of(),
                Map.of("demo/app/KotlinConsumer.java", """
                        package demo.app;
                        import demo.bridge.BridgeProps;
                        import demo.bridge.BridgeState;
                        import demo.bridge.JavaPort;
                        import demo.bridge.MultiPort;
                        public final class KotlinConsumer implements MultiPort {
                            @Override public void a() {}
                            @Override public void b() {}
                            public static int consume(BridgeProps props, BridgeState state) {
                                MultiPort p = new JavaPort();
                                p.a();
                                p.b();
                                state.record(1);
                                return props.usedByKotlin().length() + state.readByKotlin;
                            }
                        }
                        """),
                Set.of("write-only-state", "inert-config-field", "single-impl-abstraction"));

        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "write-only-state:demo.bridge.BridgeState#neverRead",
                        "inert-config-field:demo.bridge.BridgeProps#deadTimeout");
    }

    @Test
    void gradleModelLoaderParsesOtherClassesDirsAndDefaultsWhenAbsent(@TempDir Path dir) throws IOException {
        var modelDir = dir.resolve("model");
        Files.createDirectories(modelDir);
        var kotlinOut = dir.resolve("app/build/classes/kotlin/main");
        Files.writeString(modelDir.resolve("app.json"), """
                {
                  "formatVersion": 2,
                  "jakiriVersion": "%s",
                  "projectPath": ":app",
                  "buildDir": "%s",
                  "units": [
                    { "sourceSet": "main", "otherClassesDirs": ["%s"] },
                    { "sourceSet": "test" }
                  ]
                }
                """.formatted(
                        Version.CURRENT,
                        dir.resolve("app/build").toString().replace("\\", "\\\\"),
                        kotlinOut.toString().replace("\\", "\\\\")));

        var model = GradleModelLoader.readModelDir(dir, modelDir, Set.of());
        assertThat(model.units()).hasSize(2);
        assertThat(model.units().get(0).otherClassesDirs()).containsExactly(kotlinOut);
        assertThat(model.units().get(1).otherClassesDirs()).isEmpty();
    }

    private static Finding.Report analyzeMixedBuild(
            Path root,
            Map<String, String> bridgeJava,
            Map<String, String> appOtherSrc,
            Map<String, String> appStubJava,
            Set<String> rules)
            throws IOException {
        var bridgeSrc = root.resolve("bridge/src/main/java");
        var bridgeFiles = writeSources(bridgeSrc, bridgeJava);
        var appOtherSrcDir = root.resolve("app/src/main/kotlin");
        writeSources(appOtherSrcDir, appOtherSrc);

        List<Path> otherClassesDirs = List.of();
        if (!appStubJava.isEmpty()) {
            var bridgeCompiled = root.resolve("bridge/build/classes/java/main");
            var appOtherClasses = root.resolve("app/build/classes/kotlin/main");
            Files.createDirectories(bridgeCompiled);
            Files.createDirectories(appOtherClasses);
            compile(bridgeFiles, List.of(), bridgeCompiled);
            var stubFiles = writeSources(root.resolve("app-stub-src"), appStubJava);
            compile(stubFiles, List.of(bridgeCompiled), appOtherClasses);
            otherClassesDirs = List.of(appOtherClasses);
        }

        var bridgeUnit = new BuildModel.UnitModel(
                ":bridge/main",
                ":bridge",
                "main",
                false,
                false,
                List.of(bridgeSrc),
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
                List.of(),
                List.of(),
                appOtherSrc.isEmpty() ? List.of() : List.of(appOtherSrcDir),
                otherClassesDirs,
                List.of(),
                List.of(),
                List.of(),
                List.of(":bridge/main"),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
        var model = new BuildModel(root, List.of(bridgeUnit, appUnit), Set.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();
    }

    private static List<Path> writeSources(Path baseDir, Map<String, String> files) throws IOException {
        var paths = new ArrayList<Path>(files.size());
        for (var e : files.entrySet()) {
            var target = baseDir.resolve(e.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, e.getValue());
            paths.add(target);
        }
        return paths;
    }

    private static void compile(List<Path> sources, List<Path> classpath, Path outDir) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            var units = fm.getJavaFileObjectsFromPaths(sources);
            var opts = new ArrayList<String>();
            opts.add("--release");
            opts.add("21");
            opts.add("-d");
            opts.add(outDir.toString());
            if (!classpath.isEmpty()) {
                opts.add("-classpath");
                opts.add(String.join(
                        File.pathSeparator,
                        classpath.stream().map(Path::toString).toList()));
            }
            var ok = compiler.getTask(null, fm, diagnostics, opts, null, units).call();
            assertThat(ok)
                    .as("javac diagnostics: %s", diagnostics.getDiagnostics())
                    .isTrue();
        }
    }
}
