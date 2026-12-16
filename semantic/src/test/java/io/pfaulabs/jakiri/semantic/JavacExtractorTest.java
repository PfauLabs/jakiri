package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.*;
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
    private static UnitModel unit(
            String projectPath,
            Path javaDir,
            List<Path> resourceDirs,
            List<Path> otherSourceDirs,
            List<String> deps
    ) {
        return new UnitModel(
                projectPath + "/main", projectPath, "main",
                false, false, List.of(javaDir), List.of(), otherSourceDirs, resourceDirs,
                List.of(), List.of(), deps, 21, "21", "21", "UTF-8", List.of()
        );
    }

    private static BuildModel singleUnitModel(Path root, Path javaDir) {
        return singleUnitModel(root, javaDir, List.of(), List.of());
    }

    private static BuildModel singleUnitModel(Path root, Path javaDir, List<Path> resources, List<Path> otherSources) {
        return new BuildModel(
                root,
                List.of(unit(":", javaDir, resources, otherSources, List.of())),
                Set.of(), List.of(), List.of()
        );
    }

    @Nested
    class MultiModuleAndJpms {
        @Test
        void resolvesCrossUnitCallsAndImplicitOverridesInMemoryWithoutWritingClasses(@TempDir Path root) throws IOException {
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

            var facts = JavacExtractor.extract(model, Map.of(), Set.of());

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
            Files.writeString(src.resolve("demo/internal/SpiImpl.java"),
                    "package demo.internal; import demo.api.Spi; public class SpiImpl implements Spi {}");
            Files.writeString(src.resolve("module-info.java"), """
                    module demo.mod {
                        exports demo.api;
                        provides demo.api.Spi with demo.internal.SpiImpl;
                    }
                    """);

            var model = singleUnitModel(root, src);

            var facts = JavacExtractor.extract(model, Map.of(), Set.of());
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
            var facts = JavacExtractor.extract(model, Map.of(), Set.of());
            var uf = facts.units().get(0);

            assertThat(uf.catches()).anySatisfy(c -> {
                assertThat(c.isInterruptedException()).isTrue();
                assertThat(c.restoresInterrupt()).isFalse();
            });
            assertThat(uf.catches()).anySatisfy(c -> {
                assertThat(c.erasedThrownType()).isEqualTo("java.lang.IllegalStateException");
                assertThat(c.erasedThrowPos()).isNotNull();
            });
            assertThat(uf.blockingCalls())
                    .hasSize(1)
                    .first()
                    .satisfies(b -> {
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

            assertThatThrownBy(() -> JavacExtractor.extract(model, Map.of(), Set.of()))
                    .isInstanceOf(CompilationException.class)
                    .satisfies(ex -> assertThat(((CompilationException) ex).errors()).isNotEmpty());

            // In-memory fix overlay resolves the compiler error without modifying disk
            var overlayFacts = JavacExtractor.extract(
                    model,
                    Map.of(file, "package demo; public class Broken { int x = 42; }\n"),
                    Set.of()
            );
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
            var uf = JavacExtractor.extract(model, Map.of(), Set.of()).units().get(0);

            assertThat(uf.declarations())
                    .anySatisfy(d -> {
                        assertThat(d.kind()).isEqualTo(DeclKind.RECORD_COMPONENT);
                        assertThat(d.name()).isEqualTo("id");
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#alwaysOf(");
                        assertThat(d.body().returnNullability()).isEqualTo(ReturnNullability.ALWAYS_OPTIONAL_OF);
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#maybeEmpty(");
                        assertThat(d.body().returnNullability()).isEqualTo(ReturnNullability.MAYBE_EMPTY_OPTIONAL);
                    })
                    .anySatisfy(d -> {
                        assertThat(d.key()).contains("#stub()");
                        assertThat(d.body().isFakeImpl()).isTrue();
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
        private Map<String, byte[]> compileSingle(String fqName, String source) throws IOException {
            var compiler = ToolProvider.getSystemJavaCompiler();
            var stdFm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
            try (var fm = new InMemoryFileManager(stdFm, List.of(), true)) {
                var uri = java.net.URI.create("file:///abi-test/" + fqName.replace('.', '/') + ".java");
                var jfo = InMemoryFileManager.inMemorySource(uri, source);
                var task = compiler.getTask(
                        java.io.Writer.nullWriter(), fm, null, List.of("--release", "21", "-proc:none"),
                        null, List.of(jfo)
                );
                assertThat(task.call()).isTrue();
                return fm.compiledClasses();
            }
        }

        @Test
        void methodBodyAndStringLiteralChangesPreserveAbiHash() throws IOException {
            var v1 = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public String compute(int n) {
                            return "initial";
                        }
                    }
                    """);
            var v2 = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public String compute(int n) {
                            int localA = n * 3 + 7;
                            String brandNewLiteral = "completely_different_constant_pool_entry";
                            String anotherLiteral = "second_string_shifting_cp_indices";
                            return localA > 10 ? brandNewLiteral : anotherLiteral;
                        }
                    }
                    """);

            assertThat(AbiHasher.hash(v1)).isEqualTo(AbiHasher.hash(v2));
        }

        @Test
        void compileVisibleSurfaceChangesAlterAbiHash() throws IOException {
            var base = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public String compute(int n) { return "a"; }
                    }
                    """);
            var baseHash = AbiHasher.hash(base);

            // Different return type
            var diffReturn = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public CharSequence compute(int n) { return "a"; }
                    }
                    """);
            assertThat(AbiHasher.hash(diffReturn)).isNotEqualTo(baseHash);

            // Different parameter signature
            var diffParam = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public String compute(long n) { return "a"; }
                    }
                    """);
            assertThat(AbiHasher.hash(diffParam)).isNotEqualTo(baseHash);

            // Added public method
            var addedMethod = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        public String compute(int n) { return "a"; }
                        public void extra() {}
                    }
                    """);
            assertThat(AbiHasher.hash(addedMethod)).isNotEqualTo(baseHash);

            // Changed static final ConstantValue
            var diffConst = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 2;
                        public String compute(int n) { return "a"; }
                    }
                    """);
            assertThat(AbiHasher.hash(diffConst)).isNotEqualTo(baseHash);

            // Added annotation
            var addedAnno = compileSingle("demo.Api", """
                    package demo;
                    public class Api {
                        public static final int VERSION = 1;
                        @Deprecated
                        public String compute(int n) { return "a"; }
                    }
                    """);
            assertThat(AbiHasher.hash(addedAnno)).isNotEqualTo(baseHash);
        }

        @Test
        void corruptOrUnknownClassBytesFallBackSafely() {
            var h1 = AbiHasher.hash(Map.of("demo.Bad", new byte[]{1, 2, 3, 4}));
            var h2 = AbiHasher.hash(Map.of("demo.Bad", new byte[]{1, 2, 3, 5}));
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
            Files.writeString(coreFile, """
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
                    """);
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
            var cold = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache);
            var warm = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache);
            assertThat(warm).isEqualTo(cold);

            // Count cache entries written before body edit (2 units = 2 .jku files)
            List<Path> initialCacheFiles;
            try (var walk = Files.walk(cacheDir)) {
                initialCacheFiles = walk.filter(p -> p.toString().endsWith(".jku")).sorted().toList();
            }
            assertThat(initialCacheFiles).hasSize(2);

            // Body-only edit in :core preserves compile ABI, so :app stays a cache hit!
            Files.writeString(coreFile, """
                    package demo.core;
                    import java.io.IOException;
                    public record CoreApi(String label) {
                        // jakiri:ignore unused-method - kept for test
                        @SuppressWarnings("unchecked")
                        public String format(int x) {
                            String extra = "new_local_literal";
                            try {
                                if (x < 0) throw new IOException("bad input");
                                return x == 0 ? extra : label;
                            } catch (IOException e) {
                                if (e.getMessage().contains("bad")) {
                                    return "fallback";
                                }
                                throw new IllegalStateException("fail");
                            }
                        }
                    }
                    """);
            var afterBodyEditCached = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache);
            var afterBodyEditUncached = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), UnitCache.at(null));
            assertThat(afterBodyEditCached).isEqualTo(afterBodyEditUncached);

            // Only :core produced a new cache entry (total 3 .jku files, not 4!)
            List<Path> afterBodyCacheFiles;
            try (var walk = Files.walk(cacheDir)) {
                afterBodyCacheFiles = walk.filter(p -> p.toString().endsWith(".jku")).sorted().toList();
            }
            assertThat(afterBodyCacheFiles).hasSize(3);

            // Corrupt all cache files and verify clean automatic recovery
            for (var f : afterBodyCacheFiles) {
                Files.write(f, new byte[]{0x01, 0x02, 0x03});
            }
            var recovered = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache);
            assertThat(recovered).isEqualTo(afterBodyEditUncached);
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

            var coreFile = coreSrc.resolve("demo/core/Core.java").toAbsolutePath().normalize();
            var svcFile = svcSrc.resolve("demo/svc/Svc.java").toAbsolutePath().normalize();
            var appFile = appSrc.resolve("demo/app/App.java").toAbsolutePath().normalize();
            var toolsFile = toolsSrc.resolve("demo/tools/Tool.java").toAbsolutePath().normalize();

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
                            unit(":tools", toolsSrc, List.of(), List.of(), List.of())
                    ),
                    Set.of(), List.of(), List.of()
            );

            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null));
            var fullInitial = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), UnitCache.at(null));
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
                    """
            );
            assertThat(session.diagnose(updatedOverlay, Set.of())).isEmpty();
            var reextracted = session.reextract(updatedOverlay, Set.of());
            var fullUpdated = JavacExtractor.extractWithCache(model, updatedOverlay, Set.of(), UnitCache.at(null));
            assertThat(reextracted).isEqualTo(fullUpdated);
            assertThat(reextracted.externalRefs().stringLiteralFqNames()).doesNotContain("com.example.CoreLit");

            // Deleting a file in independent :tools unit matches full extract
            var afterDelete = session.reextract(Map.of(), Set.of(toolsFile));
            var fullDelete = JavacExtractor.extractWithCache(model, Map.of(), Set.of(toolsFile), UnitCache.at(null));
            assertThat(afterDelete).isEqualTo(fullDelete);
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
            Files.writeString(baseSrc.resolve("demo/u0/Base.java"),
                    "package demo.u0; public interface Base { int id(); }\n");
            units.add(new UnitModel(
                    ":u0/main", ":u0", "main", false, false,
                    List.of(baseSrc), List.of(), List.of(), List.of(),
                    List.of(), List.of(emptyApJar), List.of(),
                    21, "21", "21", "UTF-8", List.of()
            ));

            for (int i = 1; i <= 5; i++) {
                var src = root.resolve("u" + i + "/src/main/java");
                Files.createDirectories(src.resolve("demo/u" + i));
                Files.writeString(src.resolve("demo/u" + i + "/Impl" + i + ".java"),
                        "package demo.u" + i + "; import demo.u0.Base; "
                                + "public class Impl" + i + " implements Base { public int id() { return " + i + "; } }\n");
                units.add(new UnitModel(
                        ":u" + i + "/main", ":u" + i, "main", false, false,
                        List.of(src), List.of(), List.of(), List.of(),
                        List.of(), List.of(metadataApJar), List.of(":u0/main"),
                        21, "21", "21", "UTF-8", List.of()
                ));
            }

            var model = new BuildModel(root, units, Set.of(), List.of(), List.of());
            var r1 = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), UnitCache.at(null));
            var r2 = JavacExtractor.extractWithCache(model, Map.of(), Set.of(), UnitCache.at(null));
            assertThat(r1).isEqualTo(r2);
            assertThat(r1.units()).hasSize(6);
        }

        @Test
        void inMemoryFileManagerPackageIndexSupportsExactAndRecursivePrefixLookups() throws IOException {
            var classes = new TreeMap<String, byte[]>();
            classes.put("RootClass", new byte[]{1});
            classes.put("a.A1", new byte[]{2});
            classes.put("a.b.B1", new byte[]{3});
            classes.put("a.b.c.C1", new byte[]{4});
            classes.put("a.bc.BC1", new byte[]{5});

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
    }
}
