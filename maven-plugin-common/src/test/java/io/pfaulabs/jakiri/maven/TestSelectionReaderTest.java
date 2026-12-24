package io.pfaulabs.jakiri.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class TestSelectionReaderTest {
    private static final String SUREFIRE = "org.apache.maven.plugins:maven-surefire-plugin";
    private static final String FAILSAFE = "org.apache.maven.plugins:maven-failsafe-plugin";
    private static final String DEFAULTS = "**/Test*.java,**/*Test.java,**/*Tests.java,**/*TestCase.java|**/*$*";

    private static XmlElement config(String list, String... values) {
        var items = List.of(values).stream()
                .map(v -> new XmlElement(list.substring(0, list.length() - 1), v, List.of()))
                .toList();
        return new XmlElement("configuration", null, List.of(new XmlElement(list, null, items)));
    }

    private static PluginData plugin(@Nullable XmlElement config, ExecutionData... executions) {
        return new PluginData(config, List.of(executions));
    }

    @Test
    void usesSurefireDefaultsAndIgnoresUnboundFailsafe(@TempDir Path dir) {
        assertThat(TestSelectionReader.read(dir, dir, Map.of())).containsExactly(DEFAULTS);
        assertThat(TestSelectionReader.read(dir, dir, Map.of(FAILSAFE, plugin(null))))
                .containsExactly(DEFAULTS);
    }

    @Test
    void readsIncludesPerExecutionAndBoundFailsafe(@TempDir Path dir) {
        var surefire = plugin(
                config("includes", "**/*Spec.java"),
                new ExecutionData("default-test", List.of("test"), null),
                new ExecutionData("slow", List.of("test"), config("includes", "**/*Slow.java")));
        var failsafe = plugin(null, new ExecutionData("it", List.of("integration-test", "verify"), null));

        assertThat(TestSelectionReader.read(dir, dir, Map.of(SUREFIRE, surefire, FAILSAFE, failsafe)))
                .containsExactly(
                        "**/*Spec.java|**/*$*",
                        "**/*Slow.java|**/*$*",
                        "**/IT*.java,**/*IT.java,**/*ITCase.java|**/*$*");
    }

    @Test
    void givesUpOnPatternsAndProfilesItCannotFollow(@TempDir Path dir) throws IOException {
        assertThat(TestSelectionReader.read(dir, dir, Map.of(SUREFIRE, plugin(config("includes", "%regex[.*Spec.*]")))))
                .isEmpty();
        assertThat(TestSelectionReader.read(dir, dir, Map.of(SUREFIRE, plugin(config("includes", "${its}")))))
                .isEmpty();

        Files.writeString(
                dir.resolve("pom.xml"),
                "<project><profiles><profile><artifactId>maven-failsafe-plugin</artifactId></profile></profiles></project>");
        assertThat(TestSelectionReader.read(dir, dir.resolve("module"), Map.of()))
                .isEmpty();
    }

    @Test
    void moduleIsPublishedWhenReleaseProfileOfItsParentPublishes(@TempDir Path dir) throws IOException {
        Files.writeString(
                dir.resolve("pom.xml"),
                "<project><profiles><profile><id>release</id><artifactId>central-publishing-maven-plugin</artifactId>"
                        + "</profile></profiles></project>");
        var module = dir.resolve("core");

        assertThat(isPublished(dir, module, "jar", Map.of())).isTrue();
        assertThat(isPublished(dir, module, "war", Map.of())).isFalse();
        assertThat(MavenMetadataExtractor.isPublishedFromProfile(
                        dir,
                        module,
                        "jar",
                        Map.of(
                                "org.apache.maven.plugins:maven-shade-plugin",
                                plugin(new XmlElement(
                                        "configuration",
                                        null,
                                        List.of(new XmlElement("mainClass", "demo.Main", List.of()))))),
                        Map.of()))
                .isFalse();
        assertThat(isPublished(dir, module, "jar", Map.of("maven.deploy.skip", "true")))
                .isFalse();
        assertThat(isPublished(module, module, "jar", Map.of())).isFalse();
    }

    private static boolean isPublished(Path root, Path module, String packaging, Map<String, String> props) {
        return MavenMetadataExtractor.isPublishedFromProfile(root, module, packaging, Map.of(), props);
    }

    @Test
    void countsTestsThatWorkflowStartsByName(@TempDir Path dir) throws IOException {
        var workflows = Files.createDirectories(dir.resolve(".github/workflows"));
        Files.writeString(
                workflows.resolve("fuzz.yml"),
                "run: ./mvnw -pl core test -Dtest=NightlyFuzz\nrun: mvn verify -Dit.test='LiveIT,SlowIT#run'\n");

        assertThat(TestSelectionReader.read(dir, dir.resolve("core"), Map.of()))
                .containsExactly(DEFAULTS, "LiveIT,SlowIT|", "NightlyFuzz|");
    }
}
