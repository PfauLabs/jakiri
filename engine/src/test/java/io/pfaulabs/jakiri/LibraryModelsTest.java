package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

        var src = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("MyCodec.java"), """
                package demo;
                public class MyCodec implements CustomCodec {
                    public MyCodec() {}
                }
                """);
        Files.writeString(src.resolve("MyPlugin.java"), """
                package demo;
                public class MyPlugin implements PluginSpi {
                    public void run() {}
                }
                """);
        Files.writeString(src.resolve("App.java"), """
                package demo;
                import java.lang.annotation.*;
                import java.util.concurrent.CompletableFuture;

                @Retention(RetentionPolicy.RUNTIME)
                @interface CustomQuery {}

                interface CustomCodec {}
                interface PluginSpi {}

                final class LegacyClient {
                    static String callSync() { return "ok"; }
                }

                class QueryDto {
                    private String filter;
                    QueryDto(String filter) { this.filter = filter; }
                }

                public class App {
                    public static void main(String[] args) {
                        send(new QueryDto("a"));
                        Class<?> c = MyCodec.class;
                        System.out.println(c.getName());
                        CompletableFuture.supplyAsync(() -> LegacyClient.callSync());
                    }

                    static void send(@CustomQuery QueryDto q) {
                        System.out.println(q.getClass().getName());
                    }
                }
                """);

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
        var feignDir = tempDir.resolve("src/main/java/feign");
        Files.createDirectories(feignDir);
        Files.writeString(feignDir.resolve("QueryMap.java"), """
                package feign;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target({ElementType.PARAMETER, ElementType.ANNOTATION_TYPE})
                public @interface QueryMap {}
                """);

        var demoDir = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(demoDir);
        Files.writeString(demoDir.resolve("App.java"), """
                package demo;
                import feign.QueryMap;
                import java.lang.annotation.*;

                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.PARAMETER)
                @QueryMap
                @interface CompanyQuery {}

                class FilterDto {
                    private String status;
                    FilterDto(String status) { this.status = status; }
                }

                public class App {
                    public static void main(String[] args) {
                        fetch(new FilterDto("OPEN"));
                    }
                    static void fetch(@CompanyQuery FilterDto dto) {
                        System.out.println(dto.getClass().getName());
                    }
                }
                """);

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
        var libSrc = tempDir.resolve("lib-src/ext");
        var libClasses = tempDir.resolve("lib-classes");
        Files.createDirectories(libSrc);
        Files.createDirectories(libClasses);
        var f1 = libSrc.resolve("LibBase.java");
        var f2 = libSrc.resolve("LibComposed.java");
        Files.writeString(f1, """
                package ext;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target({ElementType.PARAMETER, ElementType.ANNOTATION_TYPE})
                public @interface LibBase {}
                """);
        Files.writeString(f2, """
                package ext;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.PARAMETER)
                @LibBase
                public @interface LibComposed {}
                """);
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        var rc = compiler.run(null, null, null, "-d", libClasses.toString(), f1.toString(), f2.toString());
        assertThat(rc).isZero();

        var appSrc = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(appSrc);
        Files.writeString(appSrc.resolve("App.java"), """
                package demo;
                import ext.LibComposed;

                class Payload {
                    private String token;
                    Payload(String token) { this.token = token; }
                }

                public class App {
                    public static void main(String[] args) {
                        call(new Payload("abc"));
                    }
                    static void call(@LibComposed Payload p) {
                        System.out.println(p.getClass().getName());
                    }
                }
                """);

        var unit = new UnitModel(
                ":/main",
                ":",
                "main",
                false,
                false,
                List.of(tempDir.resolve("src/main/java")),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(libClasses),
                List.of(),
                List.of(),
                List.of(),
                21,
                "21",
                "21",
                "UTF-8",
                List.of());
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
        var src = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("App.java"), """
                package demo;
                import java.lang.annotation.*;

                @Retention(RetentionPolicy.RUNTIME)
                @interface InternalEndpoint {}

                @Retention(RetentionPolicy.RUNTIME)
                @interface CustomBind {}

                @Retention(RetentionPolicy.RUNTIME)
                @interface Nullable {}

                @InternalEndpoint
                class CustomService {
                    void serve() {}
                }

                @Deprecated
                @Nullable class TrulyDead {}

                class UnreferencedWithBind {
                    @CustomBind
                    private String unused;
                }

                class LiveBean {
                    @CustomBind
                    private String bound;

                    LiveBean(String bound) {
                        this.bound = bound;
                    }
                }

                public class App {
                    public static void main(String[] args) {
                        System.out.println(new LiveBean("x").getClass().getName());
                    }
                }
                """);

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
        var r4jCb = tempDir.resolve("src/main/java/io/github/resilience4j/circuitbreaker/annotation");
        var r4jRetry = tempDir.resolve("src/main/java/io/github/resilience4j/retry/annotation");
        var micro = tempDir.resolve("src/main/java/io/micrometer/core/annotation");
        var demo = tempDir.resolve("src/main/java/demo");
        Files.createDirectories(r4jCb);
        Files.createDirectories(r4jRetry);
        Files.createDirectories(micro);
        Files.createDirectories(demo);

        Files.writeString(r4jCb.resolve("CircuitBreaker.java"), """
                package io.github.resilience4j.circuitbreaker.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface CircuitBreaker { String name(); String fallbackMethod() default ""; }
                """);
        Files.writeString(r4jRetry.resolve("Retry.java"), """
                package io.github.resilience4j.retry.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Retry { String name(); String fallbackMethod() default ""; }
                """);
        Files.writeString(micro.resolve("Timed.java"), """
                package io.micrometer.core.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Timed { String value() default ""; }
                """);
        Files.writeString(demo.resolve("UserClient.java"), """
                package demo;
                import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
                import io.github.resilience4j.retry.annotation.Retry;
                import io.micrometer.core.annotation.Timed;
                import java.util.List;

                public class UserClient {
                    @CircuitBreaker(name = "users", fallbackMethod = "fetchFallback")
                    public List<String> fetchUsers() { return List.of("a"); }

                    List<String> fetchFallback(Exception ex) { return List.of(); }

                    @Retry(name = "groups", fallbackMethod = "groupsFallback")
                    public List<String> fetchGroups() { return List.of("g"); }

                    @Timed("groups.fallback")
                    List<String> groupsFallback(Exception ex) { return List.of(); }

                    @Timed("dead.metric")
                    void deadTimedHelper() {}

                    public static void main(String[] args) {
                        var c = new UserClient();
                        System.out.println(c.fetchUsers() + "" + c.fetchGroups());
                    }
                }
                """);

        var model = TestModels.singleUnitModel(tempDir);
        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                .report();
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
        var bukkitPlugin = tempDir.resolve("src/main/java/org/bukkit/plugin/java");
        var bukkitEvent = tempDir.resolve("src/main/java/org/bukkit/event");
        var demo = tempDir.resolve("src/main/java/demo");
        var res = tempDir.resolve("src/main/resources");
        Files.createDirectories(bukkitPlugin);
        Files.createDirectories(bukkitEvent);
        Files.createDirectories(demo);
        Files.createDirectories(res);

        Files.writeString(bukkitPlugin.resolve("JavaPlugin.java"), """
                package org.bukkit.plugin.java;
                public abstract class JavaPlugin { public void onEnable() {} }
                """);
        Files.writeString(bukkitEvent.resolve("EventHandler.java"), """
                package org.bukkit.event;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface EventHandler {}
                """);
        Files.writeString(res.resolve("plugin.yml"), """
                name: Demo
                main: demo.DemoPlugin
                """);
        Files.writeString(demo.resolve("DemoPlugin.java"), """
                package demo;
                import org.bukkit.plugin.java.JavaPlugin;
                public final class DemoPlugin extends JavaPlugin {
                    @Override
                    public void onEnable() {
                        System.out.println(new JoinListener().getClass().getName());
                    }
                }
                """);
        Files.writeString(demo.resolve("JoinListener.java"), """
                package demo;
                import org.bukkit.event.EventHandler;
                final class JoinListener {
                    @EventHandler
                    public void onJoin() { greet(); }
                    private static void greet() { System.out.println("hi"); }
                }
                """);

        var model = TestModels.singleUnitModel(tempDir);
        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                .report();
        assertThat(report.findings())
                .extracting(f -> f.key())
                .doesNotContain("demo.DemoPlugin", "demo.JoinListener#onJoin()", "demo.JoinListener#greet()");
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
