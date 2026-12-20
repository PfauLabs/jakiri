package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.deslop.jvm.bytecode.BytecodeRefScanner;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BytecodeRefScannerTest {

    @Test
    void extractsTypesMethodsFieldsSubclassesAndLambdasInSymbolKeysFormat(@TempDir Path root) throws IOException {
        var bridgeSrc = SemanticTestFixtures.copyFixture("bytecode/bridge", root.resolve("bridge-src"));
        var bridgeOut = root.resolve("bridge-classes");
        var callerSrc = SemanticTestFixtures.copyFixture("bytecode/caller", root.resolve("caller-src"));
        var callerOut = root.resolve("caller-classes");
        Files.createDirectories(bridgeOut);
        Files.createDirectories(callerOut);

        compile(
                List.of(
                        bridgeSrc.resolve("demo/bridge/Notifier.java"),
                        bridgeSrc.resolve("demo/bridge/BaseService.java"),
                        bridgeSrc.resolve("demo/bridge/ConsoleNotifier.java"),
                        bridgeSrc.resolve("demo/bridge/SamePkgTarget.java")),
                List.of(),
                bridgeOut);

        compile(
                List.of(
                        callerSrc.resolve("demo/app/AppCaller.java"),
                        callerSrc.resolve("demo/bridge/SamePkgCaller.java")),
                List.of(bridgeOut),
                callerOut);

        // Include a malformed classfile alongside valid ones to verify graceful skipping
        Files.write(callerOut.resolve("Corrupt.class"), new byte[] {0x01, 0x02, 0x03});

        var result = BytecodeRefScanner.scanDirs(List.of(callerOut));

        assertThat(result.scannedOtherBytecode()).isTrue();
        assertThat(result.types())
                .contains(
                        "demo.bridge.Notifier",
                        "demo.bridge.BaseService",
                        "demo.bridge.BaseService.Nested",
                        "demo.bridge.ConsoleNotifier",
                        "demo.bridge.SamePkgTarget");
        assertThat(result.crossPackageTypes())
                .contains(
                        "demo.bridge.Notifier",
                        "demo.bridge.BaseService",
                        "demo.bridge.BaseService.Nested",
                        "demo.bridge.ConsoleNotifier")
                .doesNotContain("demo.bridge.SamePkgTarget");
        assertThat(result.methods())
                .contains(
                        "demo.bridge.Notifier#send(java.lang.String)",
                        "demo.bridge.ConsoleNotifier#<init>(java.lang.String)",
                        "demo.bridge.BaseService.Nested#<init>()",
                        "demo.bridge.BaseService.Nested#work(int[],java.lang.String[][])",
                        "demo.bridge.SamePkgTarget#ping()");
        assertThat(result.fields()).contains("demo.bridge.ConsoleNotifier#prefix", "demo.app.AppCaller#count");
        assertThat(result.implementorsBySuperFq().get("demo.bridge.BaseService"))
                .contains("demo.app.AppCaller");
        assertThat(result.implementorsBySuperFq().get("demo.bridge.Notifier"))
                .contains("demo.app.AppCaller", "<bytecode-lambda>@demo.app.AppCaller");
    }

    @Test
    void returnsNotScannedWhenNoClassFilesExist(@TempDir Path emptyDir) {
        var result = BytecodeRefScanner.scanDirs(List.of(emptyDir, emptyDir.resolve("missing")));

        assertThat(result.scannedOtherBytecode()).isFalse();
        assertThat(result.types()).isEmpty();
        assertThat(result.methods()).isEmpty();
        assertThat(result.fields()).isEmpty();
        assertThat(result.implementorsBySuperFq()).isEmpty();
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
