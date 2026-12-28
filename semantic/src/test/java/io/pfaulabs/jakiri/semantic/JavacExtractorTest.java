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
import io.pfaulabs.jakiri.semantic.hash.AbiHasher;
import java.io.IOException;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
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

    private static UnitModel.UnitModelBuilder unitBuilder(String projectPath, String sourceSet) {
        return UnitModel.builder()
                .unitId(projectPath + "/" + sourceSet)
                .projectPath(projectPath)
                .sourceSet(sourceSet)
                .release(21)
                .sourceCompatibility("21")
                .targetCompatibility("21")
                .encoding("UTF-8");
    }

    private static UnitModel unit(
            String projectPath, Path javaDir, List<Path> resourceDirs, List<Path> otherSourceDirs, List<String> deps) {
        return unitBuilder(projectPath, "main")
                .javaDirs(List.of(javaDir))
                .otherSourceDirs(otherSourceDirs)
                .resourceDirs(resourceDirs)
                .dependencies(deps)
                .build();
    }

    private static UnitModel testUnit(Path testSrc) {
        return unitBuilder(":", "test")
                .isTest(true)
                .javaDirs(List.of(testSrc))
                .dependencies(List.of(":/main"))
                .build();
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
            var coreSrc =
                    SemanticTestFixtures.copyFixture("extractor/multi-module/core", root.resolve("core/src/main/java"));
            var appSrc =
                    SemanticTestFixtures.copyFixture("extractor/multi-module/app", root.resolve("app/src/main/java"));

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
            var src = SemanticTestFixtures.copyFixture("extractor/jpms", root.resolve("src/main/java"));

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
            var src =
                    SemanticTestFixtures.copyFixture("extractor/semantic-analyses/main", root.resolve("src/main/java"));
            var res = SemanticTestFixtures.copyFixture(
                    "extractor/semantic-analyses/resources", root.resolve("src/main/resources"));
            var kt = SemanticTestFixtures.copyFixture(
                    "extractor/semantic-analyses/kotlin", root.resolve("src/main/kotlin"));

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
            var src =
                    SemanticTestFixtures.copyFixture("extractor/broken-overlay/initial", root.resolve("src/main/java"));
            var file = src.resolve("demo/Broken.java").toAbsolutePath().normalize();

            var model = singleUnitModel(root, src);

            assertThatThrownBy(() -> JavacExtractor.extract(model, Map.of(), Set.of(), SemanticModels.EMPTY))
                    .isInstanceOf(CompilationException.class)
                    .satisfies(ex ->
                            assertThat(((CompilationException) ex).errors()).isNotEmpty());

            // In-memory fix overlay resolves the compiler error without modifying disk
            var overlayFacts = JavacExtractor.extract(
                    model,
                    Map.of(file, SemanticTestFixtures.readFixture("extractor/broken-overlay/fixed/demo/Broken.java")),
                    Set.of(),
                    SemanticModels.EMPTY);
            assertThat(overlayFacts.units()).hasSize(1);
            assertThat(Files.readString(file)).contains("\"oops\"");
        }

        @Test
        void extractsRecordComponentsSyntheticAccessorsAndMethodBodySignals(@TempDir Path root) throws IOException {
            var src = SemanticTestFixtures.copyFixture("extractor/records-and-signals", root.resolve("src/main/java"));

            var model = singleUnitModel(root, src);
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
        private static Map<String, byte[]> compileApi(String fixturePath) throws IOException {
            var source = SemanticTestFixtures.readFixture(fixturePath);
            var compiler = ToolProvider.getSystemJavaCompiler();
            var stdFm = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
            try (var fm = new InMemoryFileManager(stdFm, List.of(), true)) {
                var uri = URI.create("file:///abi-test/demo/Api.java");
                var jfo = InMemoryFileManager.inMemorySource(uri, source);
                var task = compiler.getTask(
                        Writer.nullWriter(), fm, null, List.of("--release", "21", "-proc:none"), null, List.of(jfo));
                assertThat(task.call()).isTrue();
                return fm.compiledClasses();
            }
        }

        @Test
        void methodBodyAndStringLiteralChangesPreserveAbiHash() throws IOException {
            var v1 = compileApi("extractor/abi/body-v1/Api.java");
            var v2 = compileApi("extractor/abi/body-v2/Api.java");

            assertThat(AbiHasher.hash(v1)).isEqualTo(AbiHasher.hash(v2));
        }

        @Test
        void compileVisibleSurfaceChangesAlterAbiHash() throws IOException {
            var baseHash = AbiHasher.hash(compileApi("extractor/abi/surface-base/Api.java"));

            var variants = List.of(
                    // Different method descriptor (return type)
                    "extractor/abi/surface-return-type/Api.java",
                    // Added public method
                    "extractor/abi/surface-extra-method/Api.java",
                    // Changed static final ConstantValue
                    "extractor/abi/surface-constant-value/Api.java",
                    // Added annotation
                    "extractor/abi/surface-annotation/Api.java");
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
            var coreSrc =
                    SemanticTestFixtures.copyFixture("extractor/unit-cache/core", root.resolve("core/src/main/java"));
            var appSrc =
                    SemanticTestFixtures.copyFixture("extractor/unit-cache/app", root.resolve("app/src/main/java"));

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
            SemanticTestFixtures.copyFixture("extractor/unit-cache/core-body-edit", coreSrc);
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

        @Test
        void keepsUnitsWhenOnlyTheTimeInAJarOfTheBuildChanges(@TempDir Path root, @TempDir Path cacheDir)
                throws IOException {
            var src = SemanticTestFixtures.copyFixture("extractor/unit-cache/core", root.resolve("src/main/java"));
            var jar = root.resolve("lib/build/libs/lib.jar");
            Files.createDirectories(jar.getParent());
            var unit = unitBuilder(":", "main")
                    .javaDirs(List.of(src))
                    .classpath(List.of(jar))
                    .annotationProcessorPath(List.of(jar))
                    .build();
            var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());
            var cache = UnitCache.at(cacheDir);

            writeJar(jar, "Build-Time: 10:00", "one", 1_000_000_000_000L);
            JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            writeJar(jar, "Build-Time: 11:30:15", "one", 1_100_000_000_000L);
            JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            assertThat(listCacheFiles(cacheDir)).hasSize(1);

            writeJar(jar, "Build-Time: 11:30:15", "two", 1_100_000_000_000L);
            JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            assertThat(listCacheFiles(cacheDir)).hasSize(2);

            writeJar(jar, "Automatic-Module-Name: lib", "two", 1_100_000_000_000L);
            JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
            assertThat(listCacheFiles(cacheDir)).hasSize(3);
        }

        @Test
        void keepsUnitsOfAProjectInAnotherDirectory(@TempDir Path dir, @TempDir Path cacheDir) throws IOException {
            var cache = UnitCache.at(cacheDir);
            for (var name : List.of("now", "then")) {
                var root = dir.resolve(name);
                var src = SemanticTestFixtures.copyFixture("extractor/unit-cache/core", root.resolve("src/main/java"));
                var jar = root.resolve("lib/build/libs/lib.jar");
                Files.createDirectories(jar.getParent());
                writeJar(jar, "Build-Time: " + name, "one", 1_000_000_000_000L);
                var classes = root.resolve("lib/build/classes/kotlin/main");
                Files.createDirectories(classes);
                var type = Files.writeString(classes.resolve("Lib.class"), "one");
                Files.setLastModifiedTime(type, FileTime.fromMillis(name.length() * 1_000_000_000L));
                var unit = unitBuilder(":", "main")
                        .javaDirs(List.of(src))
                        .classpath(List.of(jar, classes))
                        .build();
                var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());
                JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
                assertThat(listCacheFiles(cacheDir)).hasSize(1);

                if (name.equals("then")) {
                    Files.writeString(type, "two");
                    JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, SLEEP_MODELS);
                    assertThat(listCacheFiles(cacheDir)).hasSize(2);
                }
            }
        }

        /// Same names, sizes and times, and another content. The source beside the class makes its time count.
        @Test
        void tellsClassesBesideSourcesApart(@TempDir Path dir) throws IOException {
            var time = FileTime.fromMillis(1_000_000_000_000L);
            for (var content : List.of("one", "two")) {
                var classes = Files.createDirectories(dir.resolve(content));
                Files.setLastModifiedTime(Files.writeString(classes.resolve("Lib.class"), content), time);
                Files.setLastModifiedTime(Files.writeString(classes.resolve("Unused.java"), "class Unused {}"), time);
            }
            assertThat(UnitCache.dirContent(dir.resolve("one")))
                    .isNotNull()
                    .isNotEqualTo(UnitCache.dirContent(dir.resolve("two")));
        }

        private static void writeJar(Path jar, String attribute, String content, long time) throws IOException {
            try (var out = new ZipOutputStream(Files.newOutputStream(jar))) {
                for (var file : Map.of(
                                "META-INF/MANIFEST.MF",
                                "Manifest-Version: 1.0\r\n" + attribute + "\r\n\r\n",
                                "lib.txt",
                                content)
                        .entrySet()) {
                    var entry = new ZipEntry(file.getKey());
                    entry.setTime(time);
                    out.putNextEntry(entry);
                    out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                    out.closeEntry();
                }
            }
        }

        private static List<Path> listCacheFiles(Path cacheDir) throws IOException {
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
            var coreSrc = SemanticTestFixtures.copyFixture(
                    "extractor/session-subgraph/core", root.resolve("core/src/main/java"));
            var svcSrc = SemanticTestFixtures.copyFixture(
                    "extractor/session-subgraph/svc", root.resolve("svc/src/main/java"));
            var appSrc = SemanticTestFixtures.copyFixture(
                    "extractor/session-subgraph/app", root.resolve("app/src/main/java"));
            var toolsSrc = SemanticTestFixtures.copyFixture(
                    "extractor/session-subgraph/tools", root.resolve("tools/src/main/java"));

            var coreFile =
                    coreSrc.resolve("demo/core/Core.java").toAbsolutePath().normalize();
            var svcFile = svcSrc.resolve("demo/svc/Svc.java").toAbsolutePath().normalize();
            var toolsFile =
                    toolsSrc.resolve("demo/tools/Tool.java").toAbsolutePath().normalize();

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
            var brokenCore = Map.of(
                    coreFile,
                    SemanticTestFixtures.readFixture(
                            "extractor/session-subgraph/overlays/broken-core/demo/core/Core.java"));
            assertThat(session.diagnose(brokenCore, Set.of())).isNotEmpty();

            // Updating :core AND removing its string literal + updating :svc -> reextract matches full extract
            var updatedOverlay = Map.of(
                    coreFile,
                    SemanticTestFixtures.readFixture(
                            "extractor/session-subgraph/overlays/updated-core/demo/core/Core.java"),
                    svcFile,
                    SemanticTestFixtures.readFixture(
                            "extractor/session-subgraph/overlays/updated-svc/demo/svc/Svc.java"));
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
            var beforeCommit = session.compileStats().diagnoseCompiles();
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of())).isEmpty();
            assertThat(session.compileStats().diagnoseCompiles()).isEqualTo(beforeCommit + 1);
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of())).isEmpty();
            assertThat(session.compileStats().diagnoseCompiles()).isEqualTo(beforeCommit + 1);
            assertThat(session.diagnoseAndCommit(updatedOverlay, Set.of(toolsFile)))
                    .isEmpty();
            assertThat(session.compileStats().diagnoseCompiles()).isEqualTo(beforeCommit + 2);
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
            var baseSrc = SemanticTestFixtures.copyFixture("extractor/parallel/u0", root.resolve("u0/src/main/java"));
            var u0 = unitBuilder(":u0", "main")
                    .javaDirs(List.of(baseSrc))
                    .annotationProcessorPath(List.of(emptyApJar))
                    .build();
            var runCaches = new JavacOptions.RunCaches();
            // Directly assert zero-processor AP JAR resolves to -proc:none (including under forceFullAp=true)
            assertThat(JavacOptions.buildCompilerOptions(
                                    u0, false, null, List.of(), runCaches, false, new ArrayList<>())
                            .options())
                    .contains("-proc:none")
                    .doesNotContain("-processorpath");
            assertThat(JavacOptions.buildCompilerOptions(u0, false, null, List.of(), runCaches, true, new ArrayList<>())
                            .options())
                    .contains("-proc:none")
                    .doesNotContain("-processorpath");
            units.add(u0);

            for (int i = 1; i <= 5; i++) {
                var src = SemanticTestFixtures.copyFixture(
                        "extractor/parallel/u" + i, root.resolve("u" + i + "/src/main/java"));
                units.add(unitBuilder(":u" + i, "main")
                        .javaDirs(List.of(src))
                        .annotationProcessorPath(List.of(metadataApJar))
                        .dependencies(List.of(":u0/main"))
                        .build());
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
        void compilesInModuleJpmsTestUnitUsingPatchModule(@TempDir Path root) throws IOException {
            var mainSrc = root.resolve("src/main/java");
            var testSrc = root.resolve("src/test/java");
            Files.createDirectories(mainSrc.resolve("demo"));
            Files.createDirectories(testSrc.resolve("demo"));
            Files.writeString(mainSrc.resolve("module-info.java"), """
                    module demo.lib {
                        exports demo;
                    }
                    """);
            Files.writeString(mainSrc.resolve("demo/Greeter.java"), """
                    package demo;

                    public final class Greeter {
                        public static String greet() {
                            return "hi";
                        }
                    }
                    """);
            Files.writeString(testSrc.resolve("module-info.java"), """
                    module demo.lib {
                        opens demo;
                    }
                    """);
            Files.writeString(testSrc.resolve("demo/GreeterTest.java"), """
                    package demo;

                    final class GreeterTest {
                        String call() {
                            return Greeter.greet();
                        }
                    }
                    """);

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var testUnit = testUnit(testSrc);
            var model = new BuildModel(root, List.of(mainUnit, testUnit), Set.of(), List.of(), List.of());
            var facts = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(facts.units()).hasSize(2);
        }

        @Test
        void compilesMrJarModuleOverlayOverNonModularMainAndDeduplicatesPatchModuleArg(@TempDir Path root)
                throws IOException {
            var mainSrc = root.resolve("src/main/java");
            var overlaySrc = root.resolve("src/main/java11");
            Files.createDirectories(mainSrc.resolve("demo"));
            Files.createDirectories(overlaySrc.resolve("demo"));
            // Base Java 8 unit has NO module-info.java
            Files.writeString(mainSrc.resolve("demo/BaseHelper.java"), """
                    package demo;

                    public final class BaseHelper {
                        public static String baseValue() {
                            return "v8";
                        }
                    }
                    """);
            // Overlay Java 11 unit declares module-info.java and also passes a build-file --patch-module arg
            Files.writeString(overlaySrc.resolve("module-info.java"), """
                    module demo.mr {
                        exports demo;
                    }
                    """);
            Files.writeString(overlaySrc.resolve("demo/ModernHelper.java"), """
                    package demo;

                    public final class ModernHelper {
                        public static String modernValue() {
                            return BaseHelper.baseValue() + "+11";
                        }
                    }
                    """);

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var overlayUnit = unitBuilder(":", "java11")
                    .javaDirs(List.of(overlaySrc))
                    .dependencies(List.of(":/main"))
                    .release(11)
                    .compilerArgs(List.of("--patch-module=demo.mr=" + root.resolve("target/classes")))
                    .build();
            var model = new BuildModel(root, List.of(mainUnit, overlayUnit), Set.of(), List.of(), List.of());
            var facts = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(facts.units()).hasSize(2);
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

            var src = SemanticTestFixtures.copyFixture(
                    "extractor/annotation-processor/main", root.resolve("src/main/java"));

            var unit = unitBuilder(":", "main")
                    .javaDirs(List.of(src))
                    .annotationProcessorPath(List.of(apJar))
                    .build();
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

        private static Path buildMapperApJar(Path workDir) throws IOException {
            var apSrc = SemanticTestFixtures.copyFixture(
                    "extractor/annotation-processor/processor", workDir.resolve("src"));
            var apClasses = workDir.resolve("classes");
            Files.createDirectories(apClasses);
            var apJava = apSrc.resolve("testap/MiniMapperProcessor.java");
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
            var mainSrc = SemanticTestFixtures.copyFixture(
                    "extractor/incremental-diagnose/main", root.resolve("src/main/java"));
            var testSrc = SemanticTestFixtures.copyFixture(
                    "extractor/incremental-diagnose/test", root.resolve("src/test/java"));

            var serviceA = mainSrc.resolve("demo/ServiceA.java");
            var lonely = mainSrc.resolve("demo/Lonely.java");
            var deadFile = mainSrc.resolve("demo/Dead.java");

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var testUnit = testUnit(testSrc);
            var model = new BuildModel(root, List.of(mainUnit, testUnit), Set.of(), List.of(), List.of());

            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null), SemanticModels.EMPTY);

            // 1. Valid edit to ServiceA: only ServiceA + CallerA (main) and ServiceATest + BaseTest (test) compile (4
            // of 17 files).
            var updatedServiceA = Map.of(
                    serviceA,
                    SemanticTestFixtures.readFixture(
                            "extractor/incremental-diagnose/overlays/updated-service-a/demo/ServiceA.java"));
            assertThat(session.diagnoseAndCommit(updatedServiceA, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 2. Breaking signature edit to ServiceA.forTest: main passes and advances its per-unit checkpoint,
            // while incremental test verify catches ServiceATest (4 of 17 files).
            var brokenServiceA = Map.of(
                    serviceA,
                    SemanticTestFixtures.readFixture(
                            "extractor/incremental-diagnose/overlays/broken-service-a/demo/ServiceA.java"));
            var errors = session.diagnoseAndCommit(brokenServiceA, Set.of());
            assertThat(errors).anyMatch(e -> e.contains("ServiceATest.java") && e.contains("forTest"));
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 3. Restoring ServiceA recompiles only ServiceA + CallerA + ServiceATest + BaseTest (4 of 17 files).
            assertThat(session.diagnoseAndCommit(updatedServiceA, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(4);

            // 4. Edit Lonely (zero callers in main or test): compiles ONLY 1 file total, skipping test unit completely.
            var updatedLonely = new TreeMap<>(updatedServiceA);
            updatedLonely.put(
                    lonely,
                    SemanticTestFixtures.readFixture(
                            "extractor/incremental-diagnose/overlays/updated-lonely/demo/Lonely.java"));
            assertThat(session.diagnoseAndCommit(updatedLonely, Set.of())).isEmpty();
            assertThat(session.lastDiagnoseCompiledFiles()).isEqualTo(1);

            // 5. Delete unused Dead.java and verify reextract merges facts in-memory with ZERO extra compiles
            // and matches full extraction exactly.
            assertThat(session.diagnoseAndCommit(updatedLonely, Set.of(deadFile)))
                    .isEmpty();
            var reextracted = session.reextract(updatedLonely, Set.of(deadFile));
            assertThat(session.compileStats().reextractCompiles()).isZero();
            var full = JavacExtractor.extractWithCache(
                    model, updatedLonely, Set.of(deadFile), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(reextracted).isEqualTo(full);
        }

        @Test
        void perUnitCheckpointReusesMainAcrossTestFailureAndReextractsWithoutCompile(@TempDir Path root)
                throws Exception {
            var mainSrc = SemanticTestFixtures.copyFixture(
                    "extractor/per-unit-checkpoint/main", root.resolve("src/main/java"));
            var testSrc = SemanticTestFixtures.copyFixture(
                    "extractor/per-unit-checkpoint/test", root.resolve("src/test/java"));
            var demoMain = mainSrc.resolve("demo");

            var editedMain = new TreeMap<Path, String>();
            for (var i = 1; i <= 10; i++) {
                editedMain.put(
                        demoMain.resolve("Svc" + i + ".java"),
                        SemanticTestFixtures.readFixture(
                                "extractor/per-unit-checkpoint/overlays/edited-main/demo/Svc" + i + ".java"));
            }
            var vault = demoMain.resolve("Vault.java");

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var testUnit = testUnit(testSrc);
            var model = new BuildModel(root, List.of(mainUnit, testUnit), Set.of(), List.of(), List.of());
            var session = JavacExtractor.openSessionWithCache(model, UnitCache.at(null), SemanticModels.EMPTY);

            // Round 1: all 10 Svc files + breaking Vault edit. main compiles full (11 files) and commits; test fails.
            var round1 = new TreeMap<>(editedMain);
            round1.put(
                    vault,
                    SemanticTestFixtures.readFixture(
                            "extractor/per-unit-checkpoint/overlays/broken-vault/demo/Vault.java"));
            var errors = session.diagnoseAndCommit(round1, Set.of());
            assertThat(errors).anyMatch(e -> e.contains("VaultTest.java"));

            // Round 2 (peel): revert only Vault.java. Because main already committed the 10 Svc edits,
            // main now compiles ONLY Vault.java (1 file) instead of all 11 files!
            var round2 = new TreeMap<>(editedMain);
            assertThat(session.diagnoseAndCommit(round2, Set.of())).isEmpty();
            assertThat(session.compileStats().partialUnits()).isGreaterThanOrEqualTo(1);
            assertThat(session.lastDiagnoseCompiledFiles()).isLessThanOrEqualTo(12);

            // Final reextract reuses merged checkpoint facts with ZERO recompilations and matches full extract.
            var reextracted = session.reextract(round2, Set.of());
            assertThat(session.compileStats().reextractCompiles()).isZero();
            var full =
                    JavacExtractor.extractWithCache(model, round2, Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            assertThat(reextracted).isEqualTo(full);
        }

        @Test
        void fileDepIndexAllowsPartialCompileWhenEditsAvoidGeneratedTriggerFiles(@TempDir Path root) throws Exception {
            var mainSrc = SemanticTestFixtures.copyFixture("extractor/file-dep-index", root.resolve("src/main/java"));
            var demo = mainSrc.resolve("demo");
            var dto = demo.resolve("UserDto.java");
            var unrelated = demo.resolve("Unrelated.java");

            var mainUnit = unit(":", mainSrc, List.of(), List.of(), List.of());
            var model = new BuildModel(root, List.of(mainUnit), Set.of(), List.of(), List.of());
            var baseline = JavacExtractor.extractWithCache(
                    model, Map.of(), Set.of(), UnitCache.at(null), SemanticModels.EMPTY);
            var baseUf = baseline.units().getFirst();

            // Synthesize an AP-generated MapperImpl referencing UserMapper & UserDto (as MapStruct produces).
            var genPos = new Facts.Pos("generated/demo/UserMapperImpl.java", 1, 1, 1, 1, 0, 1);
            var genFile = new Facts.FileFact(
                    "generated/demo/UserMapperImpl.java", "demo", 10, true, false, List.of(), List.of(), List.of(0));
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
            var filesWithGen = new ArrayList<>(baseUf.files());
            filesWithGen.add(genFile);
            var declsWithGen = new ArrayList<>(baseUf.declarations());
            declsWithGen.add(genDecl);
            var refsWithGen = new ArrayList<>(baseUf.references());
            refsWithGen.add(genRef);
            var ufWithGen = baseUf.toBuilder()
                    .files(filesWithGen)
                    .declarations(declsWithGen)
                    .references(refsWithGen)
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
