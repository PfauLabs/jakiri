package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LibraryModelsTest {

    @Test
    void allBuiltinPresetsParseAndLoadDeterministically() {
        var models = Config.resolveModels(null, Configuration.EMPTY);
        assertThat(models.activePackNames())
                .containsExactlyInAnyOrder(
                        "aws",
                        "bukkit-paper",
                        "clikt",
                        "dagger-guice",
                        "database",
                        "feign",
                        "firebase",
                        "graalvm",
                        "gradle-android",
                        "graphql",
                        "grpc",
                        "gson-moshi",
                        "guava",
                        "hibernate",
                        "http-clients",
                        "jackson",
                        "jakarta-ee",
                        "jdk",
                        "joda-time",
                        "junit-mockito",
                        "koin",
                        "kora",
                        "kotest-mockk",
                        "kotlin-coroutines",
                        "kotlin-serialization",
                        "kotlin-stdlib",
                        "ktor",
                        "logging",
                        "mapstruct",
                        "messaging-cache",
                        "micronaut",
                        "mybatis",
                        "observability",
                        "picocli",
                        "quarkus",
                        "reactive",
                        "resilience4j",
                        "retrofit",
                        "spring",
                        "spring-data",
                        "spring-web",
                        "static-analysis",
                        "vaadin");
        assertThat(models.reflection().payloadParamAnnotations())
                .contains("feign.QueryMap", "io.koraframework.json.common.annotation.Json");
        assertThat(models.reflection().instantiatedSupertypes())
                .contains("jakarta.validation.ConstraintValidator", "org.apache.kafka.common.serialization.Serializer");
        assertThat(models.boilerplate().resourceTypes().matches("ch.qos.logback.classic.Logger"))
                .isTrue();
        assertThat(models.boilerplate().beanAnnotations()).contains("io.koraframework.common.annotation.Component");
        assertThat(models.semanticModels().blockingCalls())
                .contains("java.lang.Thread#sleep", "okhttp3.Call#execute", "reactor.core.publisher.Mono#block*");
        assertThat(models.semanticModels().reactiveTypes()).contains("reactor.core.publisher.Mono");
    }

    @Test
    void disableModelsSuppressesBuiltInPresetAndRejectsUnknownPack() {
        var cfg = TomlParser.parse("""
                disable_models = ["feign", "hibernate"]
                """, "jakiri.toml");
        var models = Config.resolveModels(null, cfg);
        assertThat(models.activePackNames()).doesNotContain("feign", "hibernate");
        assertThat(models.reflection().payloadParamAnnotations()).doesNotContain("feign.QueryMap");
        assertThat(models.reflection().instantiatedSupertypes()).doesNotContain("org.hibernate.usertype.UserType");

        var badCfg = TomlParser.parse("""
                disable_models = ["no-such-pack"]
                """, "jakiri.toml");
        assertThatThrownBy(() -> Config.resolveModels(null, badCfg))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("unknown model pack");
    }

    @Test
    void hybridActivationScopesUnitFlagsToMatchingArtifactsOrJars() {
        var models = Config.resolveModels(null, Configuration.EMPTY);

        assertThat(models.hasReflectiveSerializer(
                        List.of("org.slf4j:slf4j-api:2.0.12"), List.of("slf4j-api-2.0.12.jar")))
                .isFalse();
        assertThat(models.hasDiContainer(List.of("org.slf4j:slf4j-api:2.0.12"), List.of("slf4j-api-2.0.12.jar")))
                .isFalse();

        assertThat(models.hasReflectiveSerializer(
                        List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1"), List.of()))
                .isTrue();

        assertThat(models.hasReflectiveSerializer(List.of("org.springframework.data:spring-data-jpa:3.3.0"), List.of()))
                .isTrue();

        assertThat(models.hasReflectiveSerializer(List.of(), List.of("jackson-databind-2.17.1.jar")))
                .isTrue();

        assertThat(models.hasDiContainer(List.of("com.google.dagger:dagger:2.51"), List.of()))
                .isTrue();
    }

    @Test
    void customModelFilesAndInlineModelsExtendAllRules(@TempDir Path tempDir) throws IOException {
        var modelsDir = tempDir.resolve("config/jakiri-models");
        Files.createDirectories(modelsDir);
        Files.writeString(modelsDir.resolve("company.toml"), """
                [reflection]
                payload_param_annotations = ["demo.CustomQuery"]
                instantiated_supertypes = ["demo.CustomCodec"]

                [roots]
                entry_supertypes = ["demo.PluginSpi"]

                [async]
                blocking_calls = ["demo.LegacyClient#callSync"]
                """);

        TestModels.copyFixture("library-models/custom-models", tempDir.resolve("src/main/java"));

        var cfg = TomlParser.parse("""
                [models]
                files = ["config/jakiri-models/*.toml"]
                """, "jakiri.toml");
        var model = TestModels.singleUnitModel(tempDir);
        var rules = Set.of("write-only-state", "overwide-visibility", "unwired-code", "blocking-in-async");

        var report =
                Analyzer.analyze(model, cfg, rules, null, Map.of(), Set.of()).report();
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("write-only-state"))
                .isEmpty();
        assertThat(report.findings())
                .filteredOn(f ->
                        f.rule().name().equals("overwide-visibility") && f.key().contains("MyCodec"))
                .isEmpty();
        assertThat(report.findings())
                .filteredOn(
                        f -> f.rule().name().equals("unwired-code") && f.key().contains("MyPlugin"))
                .isEmpty();
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("blocking-in-async"))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("demo.LegacyClient.callSync"));
    }

    @Test
    void inlineModelInJakiriTomlWorksAndRejectsUnknownFields(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("jakiri.toml"), """
                [models.reflection]
                payload_param_annotations = ["demo.InlinePayload"]
                """);
        var resolved = Config.resolve(tempDir, null);
        var models = Config.resolveModels(tempDir, resolved);
        assertThat(models.reflection().payloadParamAnnotations()).contains("demo.InlinePayload");

        assertThatThrownBy(() -> TomlParser.parse("""
                [models.reflection]
                made_up_key = ["a.B"]
                """, "jakiri.toml"))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("unknown key `made_up_key`");

        assertThatThrownBy(() -> TomlParser.parse("""
                [models.bogus]
                foo = ["a.B"]
                """, "jakiri.toml"))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("unknown model section");
    }

    @Test
    void metaAnnotationsRespectAllProjectAndOffModes(@TempDir Path tempDir) throws IOException {
        TestModels.copyFixture("library-models/meta-annotations", tempDir.resolve("src/main/java"));

        var model = TestModels.singleUnitModel(tempDir);
        var rules = Set.of("write-only-state");

        // meta_annotations = "all" (default): @CompanyQuery -> @feign.QueryMap exempts FilterDto.status
        var allReport = Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();
        assertThat(allReport.findings()).isEmpty();

        // meta_annotations = "project": @CompanyQuery is declared in the project -> still exempts FilterDto.status
        var projectCfg = TomlParser.parse("meta_annotations = \"project\"\n", "jakiri.toml");
        var projectReport = Analyzer.analyze(model, projectCfg, rules, null, Map.of(), Set.of())
                .report();
        assertThat(projectReport.findings()).isEmpty();

        // meta_annotations = "off": @CompanyQuery is NOT expanded -> FilterDto.status is reported as write-only
        var offCfg = TomlParser.parse("meta_annotations = \"off\"\n", "jakiri.toml");
        var offReport =
                Analyzer.analyze(model, offCfg, rules, null, Map.of(), Set.of()).report();
        assertThat(offReport.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.key()).isEqualTo("demo.FilterDto#status"));
    }

    @Test
    void metaAnnotationsAllVsProjectDistinguishesLibraryAnnotations(@TempDir Path tempDir) throws IOException {
        // Compile a separate "library" module with @LibTarget and @LibComposed(@LibTarget)
        // so :app sees them only as external compiled annotations (not declared in :app's sources,
        // and :lib is excluded from Program declarations by putting its compiled jar on :app's classpath).
        var libSrc = TestModels.copyFixture("library-models/meta-annotations-external/lib", tempDir.resolve("lib-src"));
        var libClasses = tempDir.resolve("lib-classes");
        Files.createDirectories(libClasses);
        var f1 = libSrc.resolve("ext/LibBase.java");
        var f2 = libSrc.resolve("ext/LibComposed.java");
        var compiler = ToolProvider.getSystemJavaCompiler();
        var rc = compiler.run(null, null, null, "-d", libClasses.toString(), f1.toString(), f2.toString());
        assertThat(rc).isZero();

        var appSrc = TestModels.copyFixture(
                "library-models/meta-annotations-external/app", tempDir.resolve("src/main/java"));

        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(appSrc))
                .classpath(List.of(libClasses))
                .build();
        var model = new BuildModel(tempDir, List.of(unit), Set.of(), List.of("demo.App"), List.of());
        var rules = Set.of("write-only-state");

        // Model registers only ext.LibBase; @LibComposed is an external library meta-annotation
        var allCfg = TomlParser.parse("""
                meta_annotations = "all"
                [models.reflection]
                payload_param_annotations = ["ext.LibBase"]
                """, "jakiri.toml");
        assertThat(Analyzer.analyze(model, allCfg, rules, null, Map.of(), Set.of())
                        .report()
                        .findings())
                .isEmpty();

        // In "project" mode, external @LibComposed -> @LibBase is NOT expanded
        var projCfg = TomlParser.parse("""
                meta_annotations = "project"
                [models.reflection]
                payload_param_annotations = ["ext.LibBase"]
                """, "jakiri.toml");
        assertThat(Analyzer.analyze(model, projCfg, rules, null, Map.of(), Set.of())
                        .report()
                        .findings())
                .singleElement()
                .satisfies(f -> assertThat(f.key()).isEqualTo("demo.Payload#token"));
    }

    @Test
    void positiveAllowlistFlagsUnknownAnnotationsWithModelHintsAndRespectsOverrides(@TempDir Path tempDir)
            throws IOException {
        TestModels.copyFixture("library-models/positive-allowlist", tempDir.resolve("src/main/java"));

        var model = TestModels.singleUnitModel(tempDir);
        var rules = Set.of("unwired-code", "write-only-state");

        // Without custom model: unknown @InternalEndpoint and @CustomBind are NOT blindly rooted,
        // and diagnostics tell the user/agent exact jakiri.toml model keys to add.
        var defaultReport = Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of())
                .report();
        assertThat(defaultReport.findings())
                .filteredOn(f -> f.key().equals("demo.CustomService"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf())
                        .contains("demo.InternalEndpoint")
                        .contains("[models.roots] entry_annotations"));
        assertThat(defaultReport.findings())
                .filteredOn(f -> f.key().equals("demo.LiveBean#bound"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf())
                        .contains("demo.CustomBind")
                        .contains("[models.roots] binding_annotations"));
        assertThat(defaultReport.findings())
                .filteredOn(f -> f.key().equals("demo.TrulyDead"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf()).doesNotContain("entry_annotations", "Nullable", "Deprecated"));

        // Registering @InternalEndpoint as entry_annotations and @CustomBind as binding_annotations:
        // CustomService and LiveBean#bound become clean, while UnreferencedWithBind and TrulyDead stay flagged.
        var configured = TomlParser.parse("""
                [models.roots]
                entry_annotations = ["demo.InternalEndpoint"]
                binding_annotations = ["demo.CustomBind"]
                """, "jakiri.toml");
        var configuredReport = Analyzer.analyze(model, configured, rules, null, Map.of(), Set.of())
                .report();
        assertThat(configuredReport.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .contains("unwired-code:demo.TrulyDead", "unwired-code:demo.UnreferencedWithBind")
                .doesNotContain("unwired-code:demo.CustomService", "write-only-state:demo.LiveBean#bound");
    }

    @Test
    void memberRefAttributesKeepResilience4jFallbacksLiveWithoutMisleadingTimedHint(@TempDir Path tempDir)
            throws IOException {
        var report = TestModels.analyzeFixture(tempDir, "library-models/resilience4j-fallbacks", "unwired-code");
        assertThat(report.findings())
                .extracting(f -> f.key())
                .doesNotContain(
                        "demo.UserClient#fetchFallback(java.lang.Exception)",
                        "demo.UserClient#groupsFallback(java.lang.Exception)")
                .contains("demo.UserClient#deadTimedHelper()");
        assertThat(report.findings())
                .filteredOn(f -> f.key().equals("demo.UserClient#deadTimedHelper()"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf()).doesNotContain("Timed", "binding_annotations"));
    }

    @Test
    void bukkitPaperPresetAndSingleSegmentPluginYmlKeepPluginAndEventHandlersLive(@TempDir Path tempDir)
            throws IOException {
        var report = TestModels.analyzeFixture(tempDir, "library-models/bukkit-paper", "unwired-code");
        assertThat(report.findings())
                .extracting(f -> f.key())
                .doesNotContain("demo.DemoPlugin", "demo.JoinListener#onJoin()", "demo.JoinListener#greet()");
    }

    /// Many teams have a base class for their plugins in a library of their own.
    @Test
    void entryPointsMayHaveAClassOfALibraryInBetween(@TempDir Path tempDir) throws IOException {
        var library = tempDir.resolve("library");
        var arguments = new ArrayList<>(List.of("-d", library.toString()));
        Map.of(
                        "org/bukkit/plugin/java/JavaPlugin",
                                "public abstract class JavaPlugin { public void onEnable() {} }",
                        "org/bukkit/event/Event", "public abstract class Event {}",
                        "org/bukkit/event/player/PlayerEvent",
                                "public abstract class PlayerEvent extends org.bukkit.event.Event {}",
                        "team/BasePlugin",
                                "public abstract class BasePlugin extends org.bukkit.plugin.java.JavaPlugin { protected abstract void start(); }")
                .forEach((name, text) -> {
                    var file = tempDir.resolve("source").resolve(name + ".java");
                    var type = name.substring(0, name.lastIndexOf('/')).replace('/', '.');
                    try {
                        Files.createDirectories(file.getParent());
                        Files.writeString(file, "package " + type + ";\n" + text);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    arguments.add(file.toString());
                });
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(new String[0])))
                .isZero();

        var report = TestModels.analyzeSingleProject(
                tempDir.resolve("project"),
                Map.of("demo/DemoPlugin.java", """
                        package demo;
                        public final class DemoPlugin extends team.BasePlugin {
                            @Override
                            protected void start() {
                                new Left().leave();
                            }
                        }
                        final class Left extends org.bukkit.event.player.PlayerEvent {
                            void leave() {}
                            public static Object getHandlerList() {
                                return "";
                            }
                            void nobody() {}
                        }
                        """),
                Map.of(),
                false,
                List.of(library),
                List.of(),
                21,
                Set.of("unwired-code"));

        assertThat(report.findings()).extracting(f -> f.key()).containsExactly("demo.Left#nobody()");
    }

    @Test
    void missingModelFileReportsClearToolError(@TempDir Path tempDir) {
        var cfg = TomlParser.parse("""
                [models]
                files = ["does-not-exist.toml"]
                """, "jakiri.toml");
        assertThatThrownBy(() -> Config.resolveModels(tempDir, cfg))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("cannot read model file");
    }
}
