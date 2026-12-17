package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.LibraryModels;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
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
        var models = LibraryModels.resolve(null, Configuration.EMPTY);
        assertThat(models.activePackNames()).containsExactlyInAnyOrder(
                "aws", "dagger-guice", "database", "feign", "gradle-android",
                "graphql", "grpc", "gson-moshi", "guava", "hibernate",
                "http-clients", "jackson", "jakarta-ee", "jdk", "joda-time",
                "junit-mockito", "kora", "logging", "mapstruct", "messaging-cache",
                "micronaut", "mybatis", "observability", "picocli", "quarkus",
                "reactive", "retrofit", "spring", "spring-data", "spring-web",
                "static-analysis"
        );
        assertThat(models.reflection().payloadParamAnnotations())
                .contains("feign.QueryMap", "io.koraframework.json.common.annotation.Json");
        assertThat(models.reflection().instantiatedSupertypes())
                .contains("jakarta.validation.ConstraintValidator", "org.apache.kafka.common.serialization.Serializer");
        assertThat(models.boilerplate().resourceTypes().matches("ch.qos.logback.classic.Logger")).isTrue();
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
        var models = LibraryModels.resolve(null, cfg);
        assertThat(models.activePackNames()).doesNotContain("feign", "hibernate");
        assertThat(models.reflection().payloadParamAnnotations()).doesNotContain("feign.QueryMap");
        assertThat(models.reflection().instantiatedSupertypes()).doesNotContain("org.hibernate.usertype.UserType");

        var badCfg = TomlParser.parse("""
                disable_models = ["no-such-pack"]
                """, "jakiri.toml");
        assertThatThrownBy(() -> LibraryModels.resolve(null, badCfg))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("unknown model pack");
    }

    @Test
    void hybridActivationScopesUnitFlagsToMatchingArtifactsOrJars() {
        var models = LibraryModels.resolve(null, Configuration.EMPTY);

        var plainUnit = emptyUnit(List.of("org.slf4j:slf4j-api:2.0.12"), List.of("slf4j-api-2.0.12.jar"));
        assertThat(models.hasReflectiveSerializer(plainUnit)).isFalse();
        assertThat(models.hasDaggerOrGuice(plainUnit)).isFalse();

        var jacksonArtifactUnit = emptyUnit(
                List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1"), List.of()
        );
        assertThat(models.hasReflectiveSerializer(jacksonArtifactUnit)).isTrue();

        var springDataGroupWildcard = emptyUnit(
                List.of("org.springframework.data:spring-data-jpa:3.3.0"), List.of()
        );
        assertThat(models.hasReflectiveSerializer(springDataGroupWildcard)).isTrue();

        var localJarFallback = emptyUnit(List.of(), List.of("jackson-databind-2.17.1.jar"));
        assertThat(models.hasReflectiveSerializer(localJarFallback)).isTrue();

        var daggerUnit = emptyUnit(List.of("com.google.dagger:dagger:2.51"), List.of());
        assertThat(models.hasDaggerOrGuice(daggerUnit)).isTrue();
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

        var report = Analyzer.analyze(model, cfg, rules, null, Map.of(), Set.of()).report();
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("write-only-state"))
                .isEmpty();
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("overwide-visibility") && f.key().contains("MyCodec"))
                .isEmpty();
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("unwired-code") && f.key().contains("MyPlugin"))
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
        var models = LibraryModels.resolve(tempDir, resolved);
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
        var allReport = Analyzer.analyze(model, Configuration.EMPTY, rules, null, Map.of(), Set.of()).report();
        assertThat(allReport.findings()).isEmpty();

        // meta_annotations = "project": @CompanyQuery is declared in the project -> still exempts FilterDto.status
        var projectCfg = TomlParser.parse("meta_annotations = \"project\"\n", "jakiri.toml");
        var projectReport = Analyzer.analyze(model, projectCfg, rules, null, Map.of(), Set.of()).report();
        assertThat(projectReport.findings()).isEmpty();

        // meta_annotations = "off": @CompanyQuery is NOT expanded -> FilterDto.status is reported as write-only
        var offCfg = TomlParser.parse("meta_annotations = \"off\"\n", "jakiri.toml");
        var offReport = Analyzer.analyze(model, offCfg, rules, null, Map.of(), Set.of()).report();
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
                ":/main", ":", "main", false, false,
                List.of(tempDir.resolve("src/main/java")),
                List.of(), List.of(), List.of(), List.of(),
                List.of(libClasses), List.of(), List.of(), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );
        var model = new BuildModel(tempDir, List.of(unit), Set.of(), List.of("demo.App"), List.of());
        var rules = Set.of("write-only-state");

        // Model registers only ext.LibBase; @LibComposed is an external library meta-annotation
        var allCfg = TomlParser.parse("""
                meta_annotations = "all"
                [models.reflection]
                payload_param_annotations = ["ext.LibBase"]
                """, "jakiri.toml");
        assertThat(Analyzer.analyze(model, allCfg, rules, null, Map.of(), Set.of()).report().findings()).isEmpty();

        // In "project" mode, external @LibComposed -> @LibBase is NOT expanded
        var projCfg = TomlParser.parse("""
                meta_annotations = "project"
                [models.reflection]
                payload_param_annotations = ["ext.LibBase"]
                """, "jakiri.toml");
        assertThat(Analyzer.analyze(model, projCfg, rules, null, Map.of(), Set.of()).report().findings())
                .singleElement()
                .satisfies(f -> assertThat(f.key()).isEqualTo("demo.Payload#token"));
    }

    @Test
    void missingModelFileReportsClearToolError(@TempDir Path tempDir) {
        var cfg = TomlParser.parse("""
                [models]
                files = ["does-not-exist.toml"]
                """, "jakiri.toml");
        assertThatThrownBy(() -> LibraryModels.resolve(tempDir, cfg))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("cannot read model file");
    }

    private static UnitFacts emptyUnit(List<String> externalArtifacts, List<String> classpathJarNames) {
        return new UnitFacts(
                ":/main", ":", "main", false, false,
                externalArtifacts, classpathJarNames, false, 21,
                false, Set.of(), Set.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()
        );
    }
}
