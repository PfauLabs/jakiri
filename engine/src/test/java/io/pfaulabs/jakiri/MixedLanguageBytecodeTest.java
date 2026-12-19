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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MixedLanguageBytecodeTest {
    @Test
    void issue7MixedBuildCallerThroughInterfaceProducesZeroFalsePositives(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                "mixed-bytecode/shared-bridge",
                "mixed-bytecode/issue7/kotlin",
                "mixed-bytecode/issue7/stub",
                Set.of("unused-contract-member", "single-impl-abstraction", "overwide-visibility", "unwired-code"));

        assertThat(report.findings()).isEmpty();
    }

    @Test
    void catchesUnusedSiblingMethodWhileRecognizingBytecodeCalledMethod(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                "mixed-bytecode/unused-sibling/bridge",
                null,
                "mixed-bytecode/unused-sibling/stub",
                Set.of("unused-contract-member"));

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.bridge.Notifier#unusedMethod()");
    }

    @Test
    void conservativeFallbackSkipsInterfaceMentionedInUncompiledNonJavaSources(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                "mixed-bytecode/shared-bridge",
                "mixed-bytecode/uncompiled-fallback/kotlin",
                null, // uncompiled mixed build -> empty otherClassesDirs
                Set.of("unused-contract-member"));

        assertThat(report.findings()).isEmpty();
    }

    @Test
    void respectsBytecodeFieldReadsConfigAccessorsAndImplementors(@TempDir Path root) throws IOException {
        var report = analyzeMixedBuild(
                root,
                "mixed-bytecode/fields-and-impls/bridge",
                null,
                "mixed-bytecode/fields-and-impls/stub",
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
            String bridgeFixture,
            @Nullable String appOtherFixture,
            @Nullable String appStubFixture,
            Set<String> rules)
            throws IOException {
        var bridgeSrc = TestModels.copyFixture(bridgeFixture, root.resolve("bridge/src/main/java"));
        var appOtherSrcDir = root.resolve("app/src/main/kotlin");
        if (appOtherFixture != null) {
            TestModels.copyFixture(appOtherFixture, appOtherSrcDir);
        }

        List<Path> otherClassesDirs = List.of();
        if (appStubFixture != null) {
            var bridgeCompiled = root.resolve("bridge/build/classes/java/main");
            var appOtherClasses = root.resolve("app/build/classes/kotlin/main");
            Files.createDirectories(bridgeCompiled);
            Files.createDirectories(appOtherClasses);
            compile(listJavaFiles(bridgeSrc), List.of(), bridgeCompiled);
            var stubSrc = TestModels.copyFixture(appStubFixture, root.resolve("app-stub-src"));
            compile(listJavaFiles(stubSrc), List.of(bridgeCompiled), appOtherClasses);
            otherClassesDirs = List.of(appOtherClasses);
        }

        var bridgeUnit = TestModels.unitBuilder(":bridge", "main")
                .javaDirs(List.of(bridgeSrc))
                .build();
        var appUnit = TestModels.unitBuilder(":app", "main")
                .otherSourceDirs(appOtherFixture == null ? List.of() : List.of(appOtherSrcDir))
                .otherClassesDirs(otherClassesDirs)
                .dependencies(List.of(":bridge/main"))
                .build();
        var model = new BuildModel(root, List.of(bridgeUnit, appUnit), Set.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();
    }

    private static List<Path> listJavaFiles(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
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
