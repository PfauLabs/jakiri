package io.github.onemorelint.jakiri.semantic;

import static org.assertj.core.api.Assertions.*;

import io.github.onemorelint.jakiri.semantic.BuildModel.UnitModel;
import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JavacExtractorTest {
    private static UnitModel unit(
            Path root,
            String projectPath,
            String sourceSet,
            Path javaDir,
            List<Path> resourceDirs,
            List<Path> otherSourceDirs,
            List<String> deps,
            boolean isTest
    ) {
        return new UnitModel(
                projectPath + "/" + sourceSet, projectPath, sourceSet, root, root.resolve("build"),
                isTest, false, List.of(javaDir), List.of(), otherSourceDirs, resourceDirs,
                List.of(), List.of(), deps, 21, "21", "21", "UTF-8", List.of(), 21, null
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
            var appUnit = unit(root, ":app", "main", appSrc, List.of(), List.of(), List.of(":core/main"), false);
            var coreUnit = unit(root, ":core", "main", coreSrc, List.of(), List.of(), List.of(), false);
            var model = new BuildModel(root, List.of(appUnit, coreUnit), Set.of(), Set.of(), List.of(), List.of(), List.of());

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

            var model = new BuildModel(
                    root,
                    List.of(unit(root, ":", "main", src, List.of(), List.of(), List.of(), false)),
                    Set.of(), Set.of(), List.of(), List.of(), List.of()
            );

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

            var model = new BuildModel(
                    root,
                    List.of(unit(root, ":", "main", src, List.of(res), List.of(kt), List.of(), false)),
                    Set.of(), Set.of(), List.of(), List.of(), List.of()
            );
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

            var model = new BuildModel(
                    root,
                    List.of(unit(root, ":", "main", root.resolve("src/main/java"), List.of(), List.of(), List.of(), false)),
                    Set.of(), Set.of(), List.of(), List.of(), List.of()
            );

            assertThatThrownBy(() -> JavacExtractor.extract(model, Map.of(), Set.of()))
                    .isInstanceOf(CompilationException.class)
                    .satisfies(ex -> assertThat(((CompilationException) ex).errors()).isNotEmpty());

            // In-memory fix overlay resolves the compiler error without modifying disk
            var overlayErrors = JavacExtractor.diagnose(
                    model,
                    Map.of(file, "package demo; public class Broken { int x = 42; }\n"),
                    Set.of()
            );
            assertThat(overlayErrors).isEmpty();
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

            var model = new BuildModel(
                    root,
                    List.of(unit(root, ":", "main", root.resolve("src/main/java"), List.of(), List.of(), List.of(), false)),
                    Set.of(), Set.of(), List.of(), List.of(), List.of()
            );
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
                        assertThat(r.targetName()).isEqualTo("aliased");
                        assertThat(r.kind()).isEqualTo(RefKind.ALIAS_WRITE);
                    })
                    .anySatisfy(r -> {
                        assertThat(r.targetName()).isEqualTo("own");
                        assertThat(r.kind()).isEqualTo(RefKind.MUTATE_COLLECTION);
                        assertThat(r.writePure()).isTrue();
                    });
        }
    }
}
