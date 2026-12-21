package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static io.pfaulabs.jakiri.TestModels.unit;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression tests for corpus audit fixes A1, A2, A3, A7a, A7b, and A11.
 */
final class AuditLivenessAndApiTest {
    private static final String UNWIRED = "unwired-code";

    @Test
    void reExportedMembersOfPackagePrivateSupertypesRespectJavaInheritanceRules(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "audit-liveness-api/reexported-api", true, UNWIRED);

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.lib.BaseError#<init>(java.lang.String)",
                        "demo.lib.BaseError#packageHelper()",
                        "demo.lib.FinalOnlyBase#protectedOnFinal()",
                        "demo.lib.InternalContract#staticUtil()",
                        "demo.lib.UnusedBase");
    }

    @Test
    void impureDeadFieldsAndThrowingOrSoleConstructorsRespectReportingAndAutofixGuards(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "audit-liveness-api/impure-field-and-guard-ctors", UNWIRED);

        var byKey = new TreeMap<String, Finding.Item>();
        for (var f : report.findings()) {
            byKey.put(f.key(), f);
        }

        assertThat(byKey.keySet())
                .containsExactlyInAnyOrder(
                        "demo.App#IMPURE_DEAD",
                        "demo.App#PURE_DEAD",
                        "demo.PublicThrowCtor#<init>()",
                        "demo.SoloNonThrowing#<init>()",
                        "demo.MultiCtor#<init>()");
        assertThat(byKey.get("demo.App#IMPURE_DEAD"))
                .isNotNull()
                .satisfies(f -> assertThat(f.autofix()).isNull());
        assertThat(byKey.get("demo.App#PURE_DEAD"))
                .isNotNull()
                .satisfies(f -> assertThat(f.autofix()).isInstanceOf(Finding.DeleteDecl.class));
        assertThat(byKey.get("demo.PublicThrowCtor#<init>()"))
                .isNotNull()
                .satisfies(f -> assertThat(f.autofix()).isNull());
        assertThat(byKey.get("demo.SoloNonThrowing#<init>()"))
                .isNotNull()
                .satisfies(f -> assertThat(f.autofix()).isNull());
        assertThat(byKey.get("demo.MultiCtor#<init>()"))
                .isNotNull()
                .satisfies(f -> assertThat(f.autofix()).isInstanceOf(Finding.DeleteDecl.class));
    }

    @Test
    void serializerTypeAnnotationsKeepBeanAccessorsFieldsAndConstructorsLiveWithoutLocalSerializer(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "audit-liveness-api/serializer-type-annotations", UNWIRED);

        var demoKeys = report.findings().stream()
                .map(Finding.Item::key)
                .filter(k -> k.startsWith("demo."))
                .toList();
        assertThat(demoKeys)
                .containsExactlyInAnyOrder(
                        "demo.AnnotatedDto#DEAD_STATIC",
                        "demo.AnnotatedDto#arbitraryDead()",
                        "demo.SubAnnotatedDto#deadHelper()");
    }

    @Test
    void crossUnitReflectiveSerializerKeepsOnlyNoArgConstructorsLiveOnReferencedTypes(@TempDir Path dir)
            throws IOException {
        var modelSrc =
                copyFixture("audit-liveness-api/cross-unit-reflective/model", dir.resolve("model/src/main/java"));
        var appSrc = copyFixture("audit-liveness-api/cross-unit-reflective/app", dir.resolve("app/src/main/java"));
        var plainSrc =
                copyFixture("audit-liveness-api/cross-unit-reflective/plain", dir.resolve("plain/src/main/java"));

        var model = new BuildModel(
                dir,
                List.of(
                        unit(":model/main", ":model", "main", false, modelSrc, List.of()),
                        unit(
                                ":app/main",
                                ":app",
                                "main",
                                false,
                                appSrc,
                                List.of(":model/main"),
                                List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1")),
                        unit(":plain/main", ":plain", "main", false, plainSrc, List.of(":model/main"))),
                Set.of(),
                List.of(),
                List.of());

        var report = Analyzer.analyze(
                        model, Configuration.EMPTY, new TreeSet<>(Set.of(UNWIRED)), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.model.CrossUnitDto#<init>(java.lang.String,int)",
                        "demo.model.CrossUnitDto#deadField",
                        "demo.model.PlainDto#<init>()");
    }

    @Test
    void executableSpringBootAppWithMavenPublishIsNotTreatedAsLibrary(@TempDir Path dir) throws IOException {
        copyGradleWrapper(dir);
        writeSpringBootStubPlugin(dir);
        Files.writeString(dir.resolve("settings.gradle.kts"), """
                rootProject.name = "boot-is-library"
                include(":boot-app", ":boot-war", ":boot-disabled", ":boot-lib")
                """);

        writeBootSubproject(dir, "boot-app", "java", "");
        writeBootSubproject(dir, "boot-war", "java", "");
        writeBootSubproject(dir, "boot-disabled", "java", """
                tasks.named("bootJar") {
                    enabled = false
                }
                """);
        writeBootSubproject(dir, "boot-lib", "`java-library`", "");

        var model = GradleModelLoader.loadFromGradle(dir, Set.of());
        var isLibByProject = new TreeMap<String, Boolean>();
        for (var u : model.units()) {
            if (u.sourceSet().equals("main")) {
                isLibByProject.put(u.projectPath(), u.isLibrary());
            }
        }

        assertThat(isLibByProject)
                .containsEntry(":boot-app", false)
                .containsEntry(":boot-war", false)
                .containsEntry(":boot-disabled", true)
                .containsEntry(":boot-lib", true);
    }

    private static void writeSpringBootStubPlugin(Path root) throws IOException {
        var pluginSrc = root.resolve("buildSrc/src/main/java/bootstub/BootStubPlugin.java");
        Files.createDirectories(pluginSrc.getParent());
        Files.writeString(pluginSrc, """
                package bootstub;

                import org.gradle.api.Plugin;
                import org.gradle.api.Project;

                public final class BootStubPlugin implements Plugin<Project> {
                    @Override
                    public void apply(Project project) {
                        String taskName = project.getName().contains("war") ? "bootWar" : "bootJar";
                        project.getTasks().register(taskName);
                    }
                }
                """);
        var props =
                root.resolve("buildSrc/src/main/resources/META-INF/gradle-plugins/org.springframework.boot.properties");
        Files.createDirectories(props.getParent());
        Files.writeString(props, "implementation-class=bootstub.BootStubPlugin\n");
    }

    private static void writeBootSubproject(Path root, String name, String javaPlugin, String extraKts)
            throws IOException {
        var sub = root.resolve(name);
        Files.createDirectories(sub);
        Files.writeString(sub.resolve("build.gradle.kts"), """
                plugins {
                    %s
                    `maven-publish`
                    id("org.springframework.boot")
                }
                java {
                    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
                }
                %s
                """.formatted(javaPlugin, extraKts));
        copyFixture("audit-liveness-api/boot-stub/demo/App.java", sub.resolve("src/main/java"));
    }

    private static void copyGradleWrapper(Path targetDir) throws IOException {
        var repoRoot = Path.of(System.getProperty("jakiri.repoRoot"));
        for (var rel : List.of(
                "gradlew",
                "gradlew.bat",
                "gradle/wrapper/gradle-wrapper.jar",
                "gradle/wrapper/gradle-wrapper.properties")) {
            var src = repoRoot.resolve(rel);
            var dst = targetDir.resolve(rel);
            Files.createDirectories(dst.getParent());
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            if (rel.equals("gradlew")) {
                dst.toFile().setExecutable(true);
            }
        }
    }
}
