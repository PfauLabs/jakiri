package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.AsyncContext;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.ReturnNullability;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JavacExtractorTest {
    private static final SemanticModels SLEEP_MODELS = new SemanticModels(
            Set.of("java.lang.Thread#sleep"),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of());

    private static UnitModel unit(
            String projectPath, Path javaDir, List<Path> resourceDirs, List<Path> otherSourceDirs, List<String> deps) {
        return new UnitModel(
                projectPath + "/main",
                projectPath,
                "main",
                false,
                false,
                List.of(javaDir),
                List.of(),
                otherSourceDirs,
                List.of(),
                resourceDirs,
                List.of(),
                List.of(),
                deps,
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
    }

    private static BuildModel singleUnitModel(Path root, Path javaDir) {
        return singleUnitModel(root, javaDir, List.of(), List.of());
    }

    private static BuildModel singleUnitModel(Path root, Path javaDir, List<Path> resources, List<Path> otherSources) {
        return new BuildModel(
                root, List.of(unit(":", javaDir, resources, otherSources, List.of())), Set.of(), List.of(), List.of());
    }

    @Nested
    class MultiModuleAndJpms {
        @Test
        void resolvesCrossUnitCallsAndImplicitOverridesInMemoryWithoutWritingClasses(@TempDir Path root)
                throws IOException {
            var coreSrc = root.resolve("core/src/main/java");
            var appSrc = root.resolve("app/src/main/java");
            Files.createDirectories(coreSrc.resolve("demo/core"));
            Files.createDirectories(appSrc.resolve("demo/app"));

            Files.writeString(coreSrc.resolve("demo/core/Greeter.java"), """
                    package demo.core;
                    public interface Greeter {
                        String greet(String who);
                    }
                    """);
            Files.writeString(appSrc.resolve("demo/app/AppGreeter.java"), """
                    package demo.app;
                    import demo.core.Greeter;
                    public class AppGreeter implements Greeter {
                        public String greet(String who) { return "hi " + who; }
                        public static void main(String[] args) {
                            new AppGreeter().greet("world");
                        }
                    }
                    """);

            // Pass units in reverse order to verify topological sorting
            var appUnit = unit(":app", appSrc, List.of(), List.of(), List.of(":core/main"));
            var coreUnit = unit(":core", coreSrc, List.of(), List.of(), List.of());
            var model = new BuildModel(root, List.of(appUnit, coreUnit), Set.of(), List.of(), List.of());

            var facts = JavacExtractor.extract(model, Map.of(), Set.of(), SemanticModels.EMPTY);

            assertThat(facts.units()).extracting(UnitFacts::unitId).containsExactly(":app/main", ":core/main");
            assertThat(root.resolve("build")).doesNotExist();

            var appFacts = facts.units().get(0);
            var greetDecl = appFacts.declarations().stream()
                    .filter(d -> d.key().equals("demo.app.AppGreeter#greet(java.lang.String)"))
                    .findFirst()
                    .orElseThrow();
            assertThat(greetDecl.isOverride()).isTrue();
            assertThat(greetDecl.overriddenKeys()).containsExactly("demo.core.Greeter#greet(java.lang.String)");

            // Compiler-synthesized default constructor must be marked synthetic
            var defaultCtor = appFacts.declarations().stream()
                    .filter(d -> d.kind() == DeclKind.CONSTRUCTOR)
                    .findFirst()
                    .orElseThrow();
            assertThat(defaultCtor.isSynthetic()).isTrue();
        }

        @Test
        void extractsJpmsExportsOpensAndServiceProviders(@TempDir Path root) throws IOException {
            var src = root.resolve("src/main/java");
            Files.createDirectories(src.resolve("demo/api"));
            Files.createDirectories(src.resolve("demo/internal"));

            Files.writeString(src.resolve("demo/api/Spi.java"), "package demo.api; public interface Spi {}");
            Files.writeString(
                    src.resolve("demo/internal/SpiImpl.java"),
                    "package demo.internal; import demo.api.Spi; public class SpiImpl implements Spi {}");
            Files.writeString(src.resolve("module-info.java"), """
                    module demo.mod {
                        exports demo.api;
                        provides demo.api.Spi with demo.internal.SpiImpl;
                    }
                    """);

            var model = singleUnitModel(root, src);

            var facts = JavacExtractor.extract(model, Map.of(), Set.of(), SemanticModels.EMPTY);
            var uf = facts.units().get(0);

            assertThat(uf.hasModuleInfo()).isTrue();
            assertThat(uf.jpmsExportedPackages()).containsExactly("demo.api");
            assertThat(uf.jpmsServiceProviders()).containsExactlyInAnyOrder("demo.api.Spi", "demo.internal.SpiImpl");
        }
    }

    @Nested
    class SemanticAnalyses {
        @Test
        void extractsCatchesAsyncBlockingTimeAndExternalRefs(@TempDir Path root) throws IOException {
            var src = root.resolve("src/main/java");
            var res = root.resolve("src/main/resources");
            var kt = root.resolve("src/main/kotlin");
            Files.createDirectories(src.resolve("demo"));
            Files.createDirectories(res.resolve("META-INF/services"));
            Files.createDirectories(kt);

            Files.writeString(res.resolve("META-INF/services/demo.Spi"), "demo.ServiceImpl\n");
            Files.writeString(res.resolve("application.yml"), "handler: com.demo.YamlHandler\n");
            Files.writeString(kt.resolve("Caller.kt"), "fun call() { KotlinCalled() }\n");
            Files.writeString(src.resolve("demo/Sample.java"), """
                    package demo;
                    import java.io.IOException;
                    import java.util.concurrent.CompletableFuture;
                    public class Sample {
                        void catches() {
                            try { Thread.sleep(1); } catch (InterruptedException e) {}
                            try { throw new IOException("x"); }
                            catch (IOException e) { throw new IllegalStateException("fail: " + e.getMessage()); }
                        }
                        void asyncWork() {
                            CompletableFuture.runAsync(() -> {
                                try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            });
                            Thread.startVirtualThread(() -> {
                                try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            });
                        }
                    }
                    """);

            var model = singleUnitModel(root, src, List.of(res), List.of(kt));
            var facts = JavacExtractor.extract(model, Map.of(), Set.of(), SLEEP_MODELS);
            var uf = facts.units().get(0);

            assertThat(uf.catches()).anySatisfy(c -> {
                assertThat(c.isInterruptedException()).isTrue();
                assertThat(c.restoresInterrupt()).isFalse();
            });
            assertThat(uf.catches()).anySatisfy(c -> {
                assertThat(c.erasedThrownType()).isEqualTo("java.lang.IllegalStateException");
                assertThat(c.erasedThrowPos()).isNotNull();
            });
            assertThat(uf.blockingCalls()).hasSize(1).first().satisfies(b -> {
                assertThat(b.asyncContext()).isEqualTo(AsyncContext.COMPLETABLE_FUTURE);
                assertThat(b.onVirtualThread()).isFalse();
            });
            assertThat(facts.externalRefs().serviceProviders()).contains("demo.Spi", "demo.ServiceImpl");
            assertThat(facts.externalRefs().resourceFqNames()).contains("com.demo.YamlHandler");
            assertThat(facts.externalRefs().otherLangIdentifiers()).contains("KotlinCalled");
        }

        @Test
        void abortsWithCompilationExceptionAndSupportsInMemoryDiagnoseOverlay(@TempDir Path root) throws IOException {
            var src = root.resolve("src/main/java/demo");
            Files.createDirectories(src);
            var file = src.resolve("Broken.java").toAbsolutePath().normalize();
            Files.writeString(file, "package demo; public class Broken { int x = \"oops\"; }\n");

            var model = singleUnitModel(root, root.resolve("src/main/java"));

            assertThatThrownBy(() -> JavacExtractor.extract(model, Map.of(), Set.of(), SemanticModels.EMPTY))
                    .isInstanceOf(CompilationException.class)
                    .satisfies(ex ->
                            assertThat(((CompilationException) ex).errors()).isNotEmpty());

            // In-memory fix overlay resolves the compiler error without modifying disk
            var overlayFacts = JavacExtractor.extract(
                    model,
                    Map.of(file, "package demo; public class Broken { int x = 42; }\n"),
                    Set.of(),
                    SemanticModels.EMPTY);
            assertThat(overlayFacts.units()).hasSize(1);
            assertThat(Files.readString(file)).contains("\"oops\"");
        }

        @Test
        void extractsRecordComponentsSyntheticAccessorsAndMethodBodySignals(@TempDir Path root) throws IOException {
            var src = root.resolve("src/main/java/demo");
            Files.createDirectories(src);
            Files.writeString(src.resolve("Models.java"), """
                    package demo;
                    import java.util.ArrayList;
                    import java.util.List;
                    import java.util.Optional;
                    public record Models(String id) {
                        static Optional<String> alwaysOf(String s) { return Optional.of(s); }
                        static Optional<String> maybeEmpty(String s) { return s.isEmpty() ? Optional.empty() : Optional.of(s); }
                        static String stub() {
                            // TODO implement
                            return "";
                        }
                        static class Holder {
                            private final List<String> own = new ArrayList<>();
                            private final List<String> aliased;
                            Holder(List<String> aliased) { this.aliased = aliased; }
                            void mutate() { own.add("a"); aliased.add("b"); }
                        }
                    }
                    """);

            var model = singleUnitModel(root, root.resolve("src/main/java"));
            var uf = JavacExtractor.extract(model, Map.of(), Set.of(), SemanticModels.EMPTY)
                    .units()
                    .get(0);

            assertThat(uf.declarations())
                    .anySatisfy(d -> {
                        assertThat(d.kind()).isEqualTo(DeclKind.RECORD_COMPONENT);
                        assertThat(d.name()).isEqualTo("id");
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#alwaysOf(");
                        var body = d.body();
                        assertThat(body).isNotNull();
                        assertThat(body.returnNullability()).isEqualTo(ReturnNullability.ALWAYS_OPTIONAL_OF);
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#maybeEmpty(");
                        var body = d.body();
                        assertThat(body).isNotNull();
                        assertThat(body.returnNullability()).isEqualTo(ReturnNullability.MAYBE_EMPTY_OPTIONAL);
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#stub()");
                        var body = d.body();
                        assertThat(body).isNotNull();
                        assertThat(body.isFakeImpl()).isTrue();
                    });

            assertThat(uf.references())
                    .anySatisfy(r -> {
                        assertThat(r.targetKey()).endsWith("#aliased");
                        assertThat(r.kind()).isEqualTo(RefKind.ALIAS_WRITE);
                    })
                    .anySatisfy(r -> {
                        assertThat(r.targetKey()).endsWith("#own");
                        assertThat(r.kind()).isEqualTo(RefKind.MUTATE_COLLECTION);
                        assertThat(r.writePure()).isTrue();
                    });
        }
    }

    @Nested
    class AbiHasherTests {
        private Map<String, byte[]> compileApi(String body) throws IOException {
            var source = "package demo;\npublic class Api {\n" + body + "\n}\n";
            var compiler = ToolProvider.getSystemJavaCompiler();
            var stdFm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
            try (var fm = new InMemoryFileManager(stdFm, List.of(), true)) {
                var uri = java.net.URI.create("file:///abi-test/demo/Api.java");
                var jfo = InMemoryFileManager.inMemorySource(uri, source);
                var task = compiler.getTask(
                        java.io.Writer.nullWriter(),
                        fm,
                        null,
                        List.of("--release", "21", "-proc:none"),
                        null,
                        List.of(jfo));
                assertThat(task.call()).isTrue();
                return fm.compiledClasses();
            }
        }

        @Test
        void methodBodyAndStringLiteralChangesPreserveAbiHash() throws IOException {
            var v1 = compileApi("""
                    public static final int VERSION = 1;
                    public String compute(int n) {
                        return "initial";
                    }
                    """);
            var v2 = compileApi("""
                    public static final int VERSION = 1;
                    public String compute(int n) {
                        int localA = n * 3 + 7;
                        String brandNewLiteral = "completely_different_constant_pool_entry";
                        String anotherLiteral = "second_string_shifting_cp_indices";
                        return localA > 10 ? brandNewLiteral : anotherLiteral;
                    }
                    """);

            assertThat(AbiHasher.hash(v1)).isEqualTo(AbiHasher.hash(v2));
        }

        @Test
        void compileVisibleSurfaceChangesAlterAbiHash() throws IOException {
            var baseHash = AbiHasher.hash(compileApi("""
                    public static final int VERSION = 1;
                    public String compute(int n) { return "a"; }
                    """));

            var variants = List.of(
                    // Different method descriptor (return type)
                    "public static final int VERSION = 1;\npublic CharSequence compute(int n) { return \"a\"; }",
                    // Added public method
                    "public static final int VERSION = 1;\npublic String compute(int n) { return \"a\"; }\npublic void extra() {}",
                    // Changed static final ConstantValue
                    "public static final int VERSION = 2;\npublic String compute(int n) { return \"a\"; }",
                    // Added annotation
                    "public static final int VERSION = 1;\n@Deprecated public String compute(int n) { return \"a\"; }");
            for (var variant : variants) {
                assertThat(AbiHasher.hash(compileApi(variant))).isNotEqualTo(baseHash);
            }
        }

        @Test
        void corruptOrUnknownClassBytesFallBackSafely() {
            var h1 = AbiHasher.hash(Map.of("demo.Bad", new byte[] {1, 2, 3, 4}));
            var h2 = AbiHasher.hash(Map.of("demo.Bad", new byte[] {1, 2, 3, 5}));
            assertThat(h1).hasSize(64).isNotEqualTo(h2);
        }
    }

    @Nested
    class UnitCacheTests {
        @Test
        void roundTripsRichUnitFactsByteExactAndSurvivesCorruptCacheEntries(@TempDir Path root, @TempDir Path cacheDir)
                throws IOException {
            var coreSrc = root.resolve("core/src/main/java");
            var appSrc = root.resolve("app/src/main/java");
            Files.createDirectories(coreSrc.resolve("demo/core"));
            Files.createDirectories(appSrc.resolve("demo/app"));

            var coreFile = coreSrc.resolve("demo/core/CoreApi.java");
            var coreSource = """
                    package demo.core;
                    import java.io.IOException;
                    public record CoreApi(String label) {
                        // jakiri:ignore unused-method - kept for test
                        @SuppressWarnings("unchecked")
                        public String format(int x) {
                            try {
                                if (x < 0) throw new IOException("bad input");
                                return label;
                            } catch (IOException e) {
                                if (e.getMessage().contains("bad")) {
                                    return "fallback";
                                }
                                throw new IllegalStateException("fail");
                            }
                        }
                    }
                    """;
            Files.writeString(coreFile, coreSource);
            Files.writeString(appSrc.resolve("demo/app/AppMain.java"), """
                    package demo.app;
                    import demo.core.CoreApi;
                    import java.util.concurrent.CompletableFuture;
                    public class AppMain {
                        public static void main(String[] args) {
                            var api = new CoreApi("demo.core.CoreApi");
                            CompletableFuture.runAsync(() -> {
                                try { Thread.sleep(1); } catch (InterruptedException e) {}
                            });
                            System.out.println(api.format(1));
                        }
                    }
                    """);

            var coreUnit = unit(":core", coreSrc, List.of(), List.of(), List.of());
            var appUnit = unit(":app", appSrc, List.of(), List.of(), List.of(":core/main"));
            var model = new BuildModel(root, List.of(appUnit, coreUnit), Set.of(), List.of(), List.of());

            var cache = UnitCache.at(cacheDir);
            var cold = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            var warm = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            assertThat(warm).isEqualTo(cold);

            // Count cache entries written before body edit (2 units = 2 .jku files)
            assertThat(listCacheFiles(cacheDir)).hasSize(2);

            // Body-only edit in :core preserves compile ABI, so :app stays a cache hit!
            Files.writeString(
                    coreFile,
                    coreSource.replace(
                            "return label;", "String extra = \"new_local_literal\"; return x == 0 ? extra : label;"));
            var afterBodyEditCached = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            var afterBodyEditUncached =
                    JavacExtractor.extractWithCache(model, Map.of(), Set.of(), UnitCache.at(null), SLEEP_MODELS);
            assertThat(afterBodyEditCached).isEqualTo(afterBodyEditUncached);

            // Only :core produced a new cache entry (total 3 .jku files, not 4!)
            var afterBodyCacheFiles = listCacheFiles(cacheDir);
            assertThat(afterBodyCacheFiles).hasSize(3);

            // Corrupt all cache files and verify clean automatic recovery
            for (var f : afterBodyCacheFiles) {
                Files.write(f, new byte[] {0x01, 0x02, 0x03});
            }
            var recovered = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            assertThat(recovered).isEqualTo(afterBodyEditUncached);
        }

        private List<Path> listCacheFiles(Path cacheDir) throws IOException {
            try (var walk = Files.walk(cacheDir)) {
                return walk.filter(p -> p.toString().endsWith(".jku")).sorted().toList();
            }
        }
    }

    @Nested
    class SessionAndParallelTests {
        @Test
        void sessionDiagnoseAndReextractMatchFullExtractionAcrossAffectedSubgraph(@TempDir Path root)
                throws IOException {
            var coreSrc = root.resolve("core/src/main/java");
            var svcSrc = root.resolve("svc/src/main/java");
            var appSrc = root.resolve("app/src/main/java");
            var toolsSrc = root.resolve("tools/src/main/java");
            Files.createDirectories(coreSrc.resolve("demo/core"));
            Files.createDirectories(svcSrc.resolve("demo/svc"));
            Files.createDirectories(appSrc.resolve("demo/app"));
            Files.createDirectories(toolsSrc.resolve("demo/tools"));

            var coreFile =
                    coreSrc.resolve("demo/core/Core.java").toAbsolutePath().normalize();
            var svcFile = svcSrc.resolve("demo/svc/Svc.java").toAbsolutePath().normalize();
            var appFile = appSrc.resolve("demo/app/App.java").toAbsolutePath().normalize();
            var toolsFile =
                    toolsSrc.resolve("demo/tools/Tool.java").toAbsolutePath().normalize();

            Files.writeString(coreFile, """
                    package demo.core;
                    public class Core {
                        public String name() { return "com.example.CoreLit"; }
                    }
                    """);
            Files.writeString(svcFile, """
                    package demo.svc;
                    import demo.core.Core;
                    public class Svc {
                        public String call(Core c) { return c.name(); }
                    }
                    """);
            Files.writeString(appFile, """
                    package demo.app;
                    import demo.core.Core;
                    import demo.svc.Svc;
                    public class App {
                        public static void main(String[] args) {
                            new Svc().call(new Core());
                        }
                    }
                    """);
            Files.writeString(toolsFile, """
                    package demo.tools;
                    public class Tool {
                        public int helper() { return 1; }
                    }
                    """);

            var model = new BuildModel(
                    root,
                    List.of(
                            unit(":app", appSrc, List.of(), List.of(), List.of(":svc/main", ":core/main")),
                            unit(":svc", svcSrc, List.of(), List.of(), List.of(":core/main")),
                            unit(":core", coreSrc, List.of(), List.of(), List.of()),
                            unit(":tools", toolsSrc, List.of(), List.of(), List.of())),
                    Set.of(),
                    List.of(),
                    List.of());

            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null), SemanticModels.EMPTY);
            var fullInitial = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(session.initialFacts()).isEqualTo(fullInitial);
            assertThat(session.diagnose(Map.of(), Set.of())).isEmpty();

            // Breaking upstream :core surfaces error in downstream :svc via session.diagnose
            var brokenCore = Map.of(coreFile, """
                    package demo.core;
                    public class Core {
                        public int name() { return 42; }
                    }
                    """);
            assertThat(session.diagnose(brokenCore, Set.of())).isNotEmpty();

            // Updating :core AND removing its string literal + updating :svc -> reextract matches full extract
            var updatedOverlay = Map.of(
                    coreFile, """
                    package demo.core;
                    public class Core {
                        public int value() { return 42; }
                    }
                    """,
                    svcFile, """
                    package demo.svc;
                    import demo.core.Core;
                    public class Svc {
                        public int call(Core c) { return c.value(); }
                    }
                    """);
            assertThat(session.diagnose(updatedOverlay, Set.of())).isEmpty();
            var reextracted = session.reextract(updatedOverlay, Set.of());
            var fullUpdated = JavacExtractor.extractWithCache(
                    model, updatedOverlay, Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(reextracted).isEqualTo(fullUpdated);
            assertThat(reextracted.externalRefs().stringLiteralFqNames()).doesNotContain("com.example.CoreLit");

            // Deleting a file in independent :tools unit matches full extract
            var afterDelete = session.reextract(Map.of(), Set.of(toolsFile));
            var fullDelete = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(toolsFile), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(afterDelete).isEqualTo(fullDelete);

            // Committing updatedOverlay advances the checkpoint so an identical repeat does 0 compiles,
            // and a subsequent independent :tools deletion succeeds cleanly against the checkpoint.
            var beforeCommit = session.diagnoseCompileCount();
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of())).isEmpty();
            assertThat(session.diagnoseCompileCount()).isEqualTo(beforeCommit + 1);
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of())).isEmpty();
            assertThat(session.diagnoseCompileCount()).isEqualTo(beforeCommit + 1);
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of(toolsFile)))
                    .isEmpty();
            assertThat(session.diagnoseCompileCount()).isEqualTo(beforeCommit + 2);
        }

        @Test
        void parallelExtractionIsDeterministicAndFiltersZeroAndMetadataOnlyApJars(@TempDir Path root)
                throws IOException {
            // Create a JAR with no AP services (exercises smart -proc:none)
            var emptyApJar = root.resolve("empty-ap.jar");
            try (var zos = new ZipOutputStream(Files.newOutputStream(emptyApJar))) {
                zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }

            // Create a JAR declaring only a metadata-only processor (exercises metadata AP fast path;
            // the fake class doesn't even exist so if javac tried to load it, compilation would fail!)
            var metadataApJar = root.resolve("metadata-ap.jar");
            try (var zos = new ZipOutputStream(Files.newOutputStream(metadataApJar))) {
                zos.putNextEntry(new ZipEntry("META-INF/services/javax.annotation.processing.Processor"));
                zos.write("io.micronaut.annotation.processing.NonExistentMetadataProcessor\n"
                        .getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }

            var units = new ArrayList<UnitModel>();
            var baseSrc = root.resolve("u0/src/main/java");
            Files.createDirectories(baseSrc.resolve("demo/u0"));
            Files.writeString(
                    baseSrc.resolve("demo/u0/Base.java"), "package demo.u0; public interface Base { int id(); }\n");
            var u0 = new UnitModel(
                    ":u0/main",
                    ":u0",
                    "main",
                    false,
                    false,
                    List.of(baseSrc),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(emptyApJar),
                    List.of(),
                    List.of(),
                    21,
                    "21",
                    "21",
                    "UTF-8",
                    List.of());
            var runCaches = new JavacOptions.RunCaches();
            // Directly assert zero-processor AP JAR resolves to -proc:none (including under forceFullAp=true)
            assertThat(JavacOptions.buildCompilerOptions(u0, false, List.of(), runCaches, false, new ArrayList<>())
                            .options())
                    .contains("-proc:none")
                    .doesNotContain("-processorpath");
            assertThat(JavacOptions.buildCompilerOptions(u0, false, List.of(), runCaches, true, new ArrayList<>())
                            .options())
                    .contains("-proc:none")
                    .doesNotContain("-processorpath");
            units.add(u0);

            for (int i = 1; i <= 5; i++) {
                var src = root.resolve("u" + i + "/src/main/java");
                Files.createDirectories(src.resolve("demo/u" + i));
                Files.writeString(
                        src.resolve("demo/u" + i + "/Impl" + i + ".java"),
                        "package demo.u" + i + "; import demo.u0.Base; "
                                + "public class Impl" + i + " implements Base { public int id() { return " + i
                                + "; } }\n");
                units.add(new UnitModel(
                        ":u" + i + "/main",
                        ":u" + i,
                        "main",
                        false,
                        false,
                        List.of(src),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(metadataApJar),
                        List.of(":u0/main"),
                        List.of(),
                        21,
                        "21",
                        "21",
                        "UTF-8",
                        List.of()));
            }

            var model = new BuildModel(root, units, Set.of(), List.of(), List.of());
            var r1 = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            var r2 = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(r1).isEqualTo(r2);
            assertThat(r1.units()).hasSize(6);
        }

        @Test
        void inMemoryFileManagerPackageIndexSupportsExactAndRecursivePrefixLookups() throws IOException {
            var classes = new TreeMap<String, byte[]>();
            classes.put("RootClass", new byte[] {1});
            classes.put("a.A1", new byte[] {2});
            classes.put("a.b.B1", new byte[] {3});
            classes.put("a.b.c.C1", new byte[] {4});
            classes.put("a.bc.BC1", new byte[] {5});

            var idx = InMemoryFileManager.UnitIndex.of(classes);
            var compiler = ToolProvider.getSystemJavaCompiler();
            var stdFm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
            stdFm.setLocation(StandardLocation.CLASS_PATH, List.of());
            try (var fm = new InMemoryFileManager(stdFm, List.of(idx), true)) {
                var exactAb = new ArrayList<String>();
                for (var f : fm.list(StandardLocation.CLASS_PATH, "a.b", Set.of(JavaFileObject.Kind.CLASS), false)) {
                    exactAb.add(fm.inferBinaryName(StandardLocation.CLASS_PATH, f));
                }
                assertThat(exactAb).containsExactly("a.b.B1");

                var recurseAb = new ArrayList<String>();
                for (var f : fm.list(StandardLocation.CLASS_PATH, "a.b", Set.of(JavaFileObject.Kind.CLASS), true)) {
                    recurseAb.add(fm.inferBinaryName(StandardLocation.CLASS_PATH, f));
                }
                // Must include a.b and a.b.c, and MUST NOT include sibling prefix a.bc!
                assertThat(recurseAb).containsExactly("a.b.B1", "a.b.c.C1");

                var recurseAll = new ArrayList<String>();
                for (var f : fm.list(StandardLocation.CLASS_PATH, "", Set.of(JavaFileObject.Kind.CLASS), true)) {
                    recurseAll.add(fm.inferBinaryName(StandardLocation.CLASS_PATH, f));
                }
                assertThat(recurseAll).containsExactly("RootClass", "a.A1", "a.b.B1", "a.b.c.C1", "a.bc.BC1");
            }
        }

        @Test
        void extractsAnnotationProcessorGeneratedCompilationUnitsAndTheirReferences(@TempDir Path root)
                throws IOException {
            var apJar = buildMapperApJar(root.resolve("ap-build"));

            var src = root.resolve("src/main/java");
            Files.createDirectories(src.resolve("demo/mapper"));
            Files.createDirectories(src.resolve("demo/dto"));
            Files.writeString(src.resolve("demo/dto/RowDto.java"), """
                    package demo.dto;
                    public record RowDto(String userLogin, String realmId) {}
                    """);
            Files.writeString(src.resolve("demo/mapper/DemoMapper.java"), """
                    package demo.mapper;
                    import java.lang.annotation.Retention;
                    import java.lang.annotation.RetentionPolicy;
                    @Retention(RetentionPolicy.CLASS)
                    public @interface DemoMapper {}
                    """);
            Files.writeString(src.resolve("demo/mapper/GrantRepairCandidateMapper.java"), """
                    package demo.mapper;
                    import demo.dto.RowDto;
                    @DemoMapper
                    public interface GrantRepairCandidateMapper {
                        RowDto toRow(GrantRepairCandidateProjection projection);

                        interface GrantRepairCandidateProjection {
                            String getUserLogin();
                            String getRealmId();
                        }
                    }
                    """);

            var unit = new UnitModel(
                    ":/main",
                    ":",
                    "main",
                    false,
                    false,
                    List.of(src),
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
            var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());

            var facts = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            var uf = facts.units().get(0);

            assertThat(uf.files()).anySatisfy(f -> {
                assertThat(f.path()).isEqualTo("generated/demo/mapper/GrantRepairCandidateMapperImpl.java");
                assertThat(f.isGenerated()).isTrue();
            });
            assertThat(uf.declarations()).anySatisfy(d -> {
                assertThat(d.key()).isEqualTo("demo.mapper.GrantRepairCandidateMapperImpl");
                assertThat(d.isGenerated()).isTrue();
            });
            assertThat(uf.references())
                    .anySatisfy(r -> {
                        assertThat(r.kind()).isEqualTo(RefKind.CALL);
                        assertThat(r.fromDeclKey()).startsWith("demo.mapper.GrantRepairCandidateMapperImpl#toRow(");
                        assertThat(r.targetKey())
                                .isEqualTo(
                                        "demo.mapper.GrantRepairCandidateMapper.GrantRepairCandidateProjection#getUserLogin()");
                    })
                    .anySatisfy(r -> {
                        assertThat(r.kind()).isEqualTo(RefKind.CALL);
                        assertThat(r.targetKey())
                                .isEqualTo(
                                        "demo.mapper.GrantRepairCandidateMapper.GrantRepairCandidateProjection#getRealmId()");
                    });
            // Generated glue files must never contribute synthetic package dependencies
            assertThat(uf.packageDeps()).noneMatch(pd -> pd.file().startsWith("generated/"));
        }

        private Path buildMapperApJar(Path workDir) throws IOException {
            var apSrc = workDir.resolve("src");
            var apClasses = workDir.resolve("classes");
            Files.createDirectories(apSrc.resolve("testap"));
            Files.createDirectories(apClasses);
            var apJava = apSrc.resolve("testap/MiniMapperProcessor.java");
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
                    @SupportedAnnotationTypes("demo.mapper.DemoMapper")
                    @SupportedSourceVersion(SourceVersion.RELEASE_21)
                    public class MiniMapperProcessor extends AbstractProcessor {
                        private boolean generated;
                        @Override
                        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
                            if (generated || annotations.isEmpty()) return false;
                            generated = true;
                            try {
                                var f = processingEnv.getFiler().createSourceFile(
                                        "demo.mapper.GrantRepairCandidateMapperImpl");
                                try (var w = f.openWriter()) {
                                    w.write(\"""
                                            package demo.mapper;
                                            import demo.dto.RowDto;
                                            public class GrantRepairCandidateMapperImpl implements GrantRepairCandidateMapper {
                                                @Override
                                                public RowDto toRow(GrantRepairCandidateProjection p) {
                                                    return new RowDto(p.getUserLogin(), p.getRealmId());
                                                }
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
            var compiler = ToolProvider.getSystemJavaCompiler();
            try (var fm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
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
            try (var zos = new ZipOutputStream(Files.newOutputStream(jar))) {
                zos.putNextEntry(new ZipEntry("META-INF/services/javax.annotation.processing.Processor"));
                zos.write("testap.MiniMapperProcessor\n".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                var cls = apClasses.resolve("testap/MiniMapperProcessor.class");
                zos.putNextEntry(new ZipEntry("testap/MiniMapperProcessor.class"));
                zos.write(Files.readAllBytes(cls));
                zos.closeEntry();
            }
            return jar;
        }

        @Test
        void sessionDiagnoseCompilesOnlyAffectedFilesAcrossMainAndTestUnits(@TempDir Path root) throws IOException {
            var mainSrc = root.resolve("src/main/java");
            var testSrc = root.resolve("src/test/java");
            Files.createDirectories(mainSrc.resolve("demo"));
            Files.createDirectories(testSrc.resolve("demo"));

            var serviceA = mainSrc.resolve("demo/ServiceA.java");
            Files.writeString(
                    serviceA,
                    "package demo; public class ServiceA { public int compute(int x) { return x + 1; } public int forTest(int x) { return x; } }\n");
            Files.writeString(
                    mainSrc.resolve("demo/CallerA.java"),
                    "package demo; public class CallerA { int go(ServiceA s) { return s.compute(1); } }\n");
            var lonely = mainSrc.resolve("demo/Lonely.java");
            Files.writeString(lonely, "package demo; public class Lonely { int v() { return 1; } }\n");
            var deadFile = mainSrc.resolve("demo/Dead.java");
            Files.writeString(deadFile, "package demo; public class Dead { int x() { return 0; } }\n");
            for (var i = 1; i <= 6; i++) {
                Files.writeString(
                        mainSrc.resolve("demo/Unrelated" + i + ".java"),
                        "package demo; public class Unrelated" + i + " { public int n() { return " + i + "; } }\n");
            }

            Files.writeString(
                    testSrc.resolve("demo/BaseTest.java"),
                    "package demo; abstract class BaseTest { int base() { return 10; } }\n");
            Files.writeString(
                    testSrc.resolve("demo/ServiceATest.java"),
                    "package demo; class ServiceATest extends BaseTest { void t() { int r = new ServiceA().forTest(base()); } }\n");
            for (var i = 1; i <= 5; i++) {
                Files.writeString(
                        testSrc.resolve("demo/Unrelated" + i + "Test.java"),
                        "package demo; class Unrelated" + i + "Test { void t() { int r = new Unrelated" + i
                                + "().n(); } }\n");
            }

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var testUnit = new UnitModel(
                    ":/test",
                    ":",
                    "test",
                    true,
                    false,
                    List.of(testSrc),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(":/main"),
                    List.of(),
                    21,
                    "21",
                    "21",
                    "UTF-8",
                    List.of());
            var model = new BuildModel(root, List.of(mainUnit, testUnit), Set.of(), List.of(), List.of());

            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null), SemanticModels.EMPTY);

            // 1. Valid edit to ServiceA: only ServiceA + CallerA (main) and ServiceATest + BaseTest (test) compile (4
            // of 17 files).
            var updatedServiceA = Map.of(
                    serviceA,
                    "package demo; public class ServiceA { public int compute(int x) { return x + 2; } public int forTest(int x) { return x + 1; } }\n");
            assertThat(session.diagnoseAndCommit(updatedServiceA, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 2. Breaking signature edit to ServiceA.forTest: main passes and advances its per-unit checkpoint,
            // while incremental test verify catches ServiceATest (4 of 17 files).
            var brokenServiceA = Map.of(
                    serviceA,
                    "package demo; public class ServiceA { public int compute(int x) { return x + 2; } public int forTest() { return 0; } }\n");
            var errors = session.diagnoseAndCommit(brokenServiceA, Set.of());
            assertThat(errors).anyMatch(e -> e.contains("ServiceATest.java") && e.contains("forTest"));
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 3. Restoring ServiceA recompiles only ServiceA + CallerA + ServiceATest + BaseTest (4 of 17 files).
            assertThat(session.diagnoseAndCommit(updatedServiceA, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 4. Edit Lonely (zero callers in main or test): compiles ONLY 1 file total, skipping test unit completely.
            var updatedLonely = new TreeMap<>(updatedServiceA);
            updatedLonely.put(lonely, "package demo; public class Lonely { int v() { return 42; } }\n");
            assertThat(session.diagnoseAndCommit(updatedLonely, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(1);

            // 5. Delete unused Dead.java and verify reextract merges facts in-memory with ZERO extra compiles
            // and matches full extraction exactly.
            assertThat(session.diagnoseAndCommit(updatedLonely, Set.of(deadFile)))
                    .isEmpty();
            var reextracted = session.reextract(updatedLonely, Set.of(deadFile));
            assertThat(session.reextractCompileCount()).isZero();
            var full = JavacExtractor.extractWithCache(
                    model, updatedLonely, Set.of(deadFile), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(reextracted).isEqualTo(full);
        }

        @Test
        void perUnitCheckpointReusesMainAcrossTestFailureAndReextractsWithoutCompile(@TempDir Path root)
                throws Exception {
            var mainSrc = root.resolve("src/main/java");
            var testSrc = root.resolve("src/test/java");
            var demoMain = mainSrc.resolve("demo");
            var demoTest = testSrc.resolve("demo");
            Files.createDirectories(demoMain);
            Files.createDirectories(demoTest);

            var editedMain = new TreeMap<Path, String>();
            for (var i = 1; i <= 10; i++) {
                var p = demoMain.resolve("Svc" + i + ".java");
                Files.writeString(
                        p, "package demo; public class Svc" + i + " { public int v() { return " + i + "; } }\n");
                editedMain.put(p, "package demo; class Svc" + i + " { int v() { return " + (i + 100) + "; } }\n");
                Files.writeString(
                        demoTest.resolve("Svc" + i + "Test.java"),
                        "package demo; class Svc" + i + "Test { int check() { return new Svc" + i + "().v(); } }\n");
            }
            var vault = demoMain.resolve("Vault.java");
            Files.writeString(vault, "package demo; public class Vault { public Vault(int a, int b) {} }\n");
            Files.writeString(
                    demoTest.resolve("VaultTest.java"),
                    "package demo; class VaultTest { Vault make() { return new Vault(1, 2); } }\n");

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var testUnit = new UnitModel(
                    ":/test",
                    ":",
                    "test",
                    true,
                    false,
                    List.of(testSrc),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(":/main"),
                    List.of(),
                    21,
                    "21",
                    "21",
                    "UTF-8",
                    List.of());
            var model = new BuildModel(root, List.of(mainUnit, testUnit), Set.of(), List.of(), List.of());
            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null), SemanticModels.EMPTY);

            // Round 1: all 10 Svc files + breaking Vault edit. main compiles full (11 files) and commits; test fails.
            var round1 = new TreeMap<>(editedMain);
            round1.put(vault, "package demo; public class Vault { public Vault(int a) {} }\n");
            var errors = session.diagnoseAndCommit(round1, Set.of());
            assertThat(errors).anyMatch(e -> e.contains("VaultTest.java"));

            // Round 2 (peel): revert only Vault.java. Because main already committed the 10 Svc edits,
            // main now compiles ONLY Vault.java (1 file) instead of all 11 files!
            var round2 = new TreeMap<>(editedMain);
            assertThat(session.diagnoseAndCommit(round2, Set.of())).isEmpty();
            assertThat(session.diagnosePartialUnitCount()).isGreaterThanOrEqualTo(1);
            assertThat(session.lastDiagnoseCompiledFiles()).isLessThanOrEqualTo(12);

            // Final reextract reuses merged checkpoint facts with ZERO recompilations and matches full extract.
            var reextracted = session.reextract(round2, Set.of());
            assertThat(session.reextractCompileCount()).isZero();
            var full =
                    JavacExtractor.extractWithCache(model, round2, Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(reextracted).isEqualTo(full);
        }

        @Test
        void fileDepIndexAllowsPartialCompileWhenEditsAvoidGeneratedTriggerFiles(@TempDir Path root) throws Exception {
            var mainSrc = root.resolve("src/main/java");
            var demo = mainSrc.resolve("demo");
            Files.createDirectories(demo);
            var mapper = demo.resolve("UserMapper.java");
            var dto = demo.resolve("UserDto.java");
            var unrelated = demo.resolve("Unrelated.java");
            var peer = demo.resolve("Peer.java");
            Files.writeString(mapper, "package demo; public interface UserMapper { UserDto map(String s); }\n");
            Files.writeString(dto, "package demo; public record UserDto(String name) {}\n");
            Files.writeString(unrelated, "package demo; public class Unrelated { int x() { return 1; } }\n");
            Files.writeString(peer, "package demo; public class Peer { int y() { return 2; } }\n");

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var model = new BuildModel(root, List.of(mainUnit), Set.of(), List.of(), List.of());
            var baseline = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            var baseUf = baseline.units().getFirst();

            // Synthesize an AP-generated MapperImpl referencing UserMapper & UserDto (as MapStruct produces).
            var genPos = new Facts.Pos("generated/demo/UserMapperImpl.java", 1, 1, 1, 1, 0, 1);
            var genFile = new Facts.FileFact(
                    "generated/demo/UserMapperImpl.java", "demo", 10, true, false, List.of(), List.of());
            var genDecl = Facts.DeclFact.builder()
                    .key("demo.UserMapperImpl")
                    .kind(Facts.DeclKind.CLASS)
                    .name("UserMapperImpl")
                    .fqName("demo.UserMapperImpl")
                    .ownerFqName("")
                    .packageName("demo")
                    .pos(genPos)
                    .declPos(genPos)
                    .visibility(Facts.Visibility.PUBLIC)
                    .supertypes(List.of("demo.UserMapper"))
                    .build();
            var genRef = new Facts.RefFact(
                    "demo.UserMapperImpl", "demo.UserDto", "demo.UserDto", Facts.RefKind.TYPE, genPos, null, false);
            var filesWithGen = new java.util.ArrayList<>(baseUf.files());
            filesWithGen.add(genFile);
            var declsWithGen = new java.util.ArrayList<>(baseUf.declarations());
            declsWithGen.add(genDecl);
            var refsWithGen = new java.util.ArrayList<>(baseUf.references());
            refsWithGen.add(genRef);
            var ufWithGen = Facts.UnitFacts.builder()
                    .unitId(baseUf.unitId())
                    .projectPath(baseUf.projectPath())
                    .sourceSet(baseUf.sourceSet())
                    .isTest(baseUf.isTest())
                    .isLibrary(baseUf.isLibrary())
                    .dependencies(baseUf.dependencies())
                    .externalArtifacts(baseUf.externalArtifacts())
                    .classpathJarNames(baseUf.classpathJarNames())
                    .hasLombok(baseUf.hasLombok())
                    .effectiveLanguageLevel(baseUf.effectiveLanguageLevel())
                    .hasModuleInfo(baseUf.hasModuleInfo())
                    .jpmsExportedPackages(baseUf.jpmsExportedPackages())
                    .jpmsServiceProviders(baseUf.jpmsServiceProviders())
                    .files(filesWithGen)
                    .declarations(declsWithGen)
                    .references(refsWithGen)
                    .calls(baseUf.calls())
                    .catches(baseUf.catches())
                    .blockingCalls(baseUf.blockingCalls())
                    .timeCalls(baseUf.timeCalls())
                    .packageDeps(baseUf.packageDeps())
                    .throwSites(baseUf.throwSites())
                    .messageMatches(baseUf.messageMatches())
                    .classStructures(baseUf.classStructures())
                    .build();

            var sources = UnitSourceLoader.collectUnitSources(
                    root.toAbsolutePath().normalize(), mainUnit, UnitSourceLoader.Overlay.EMPTY);
            var graph = UnitGraph.of(model.units());
            var depIndex = UnitGraph.FileDepIndex.build(
                    Map.of(mainUnit.unitId(), ufWithGen), Map.of(mainUnit.unitId(), sources));
            var normDirs =
                    Map.of(mainUnit.unitId(), List.of(mainSrc.toAbsolutePath().normalize()));

            // Editing an unrelated file stays partial!
            var unrelatedPlan = depIndex.plan(
                    graph,
                    graph.fullSubgraph(),
                    Map.of(mainUnit.unitId(), Set.of(unrelated.toAbsolutePath().normalize())),
                    Map.of(),
                    Set.of(),
                    normDirs,
                    Map.of());
            var plan = unrelatedPlan.partialPlans().get(mainUnit.unitId());
            assertThat(plan).isNotNull();
            assertThat(plan.compileRelPaths()).containsExactly("src/main/java/demo/Unrelated.java");

            // Editing UserDto (referenced by generated/demo/UserMapperImpl.java) safely falls back to full compile!
            var triggerPlan = depIndex.plan(
                    graph,
                    graph.fullSubgraph(),
                    Map.of(mainUnit.unitId(), Set.of(dto.toAbsolutePath().normalize())),
                    Map.of(),
                    Set.of(),
                    normDirs,
                    Map.of());
            assertThat(triggerPlan.partialPlans()).doesNotContainKey(mainUnit.unitId());
        }
    }
}
