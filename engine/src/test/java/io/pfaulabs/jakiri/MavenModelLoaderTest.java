package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

final class MavenModelLoaderTest {

    @Test
    void discoversMaven3AndMaven4ReactorRootsAndDualBuildPriority(@TempDir Path dir) throws IOException {
        // Maven 3 multi-module reactor (<modules>)
        var m3Root = dir.resolve("m3");
        var m3SubSrc = m3Root.resolve("core/src/main/java");
        Files.createDirectories(m3SubSrc);
        Files.writeString(m3Root.resolve("pom.xml"), """
                <project>
                  <packaging>pom</packaging>
                  <modules><module>core</module></modules>
                </project>
                """);
        Files.writeString(m3Root.resolve("core/pom.xml"), "<project><artifactId>core</artifactId></project>");

        var m3Resolved = BuildModelLoader.findBuildRoot(m3SubSrc);
        assertThat(m3Resolved.system()).isEqualTo(BuildModelLoader.BuildSystem.MAVEN);
        assertThat(m3Resolved.rootDir()).isEqualTo(m3Root.toAbsolutePath().normalize());

        // Maven 4 reactor (<subprojects> + root="true" stops upward walk even if outer folder has pom.xml)
        var outer = dir.resolve("outer");
        var m4Root = outer.resolve("m4");
        var m4Sub = m4Root.resolve("app");
        Files.createDirectories(m4Sub);
        Files.writeString(
                outer.resolve("pom.xml"),
                "<project><packaging>pom</packaging><modules><module>m4</module></modules></project>");
        Files.writeString(m4Root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.1.0" root="true">
                  <modelVersion>4.1.0</modelVersion>
                  <packaging>pom</packaging>
                  <subprojects><subproject>app</subproject></subprojects>
                </project>
                """);
        Files.writeString(m4Sub.resolve("pom.xml"), "<project><parent/><artifactId>app</artifactId></project>");

        var m4Resolved = BuildModelLoader.findBuildRoot(m4Sub);
        assertThat(m4Resolved.system()).isEqualTo(BuildModelLoader.BuildSystem.MAVEN);
        assertThat(m4Resolved.rootDir()).isEqualTo(m4Root.toAbsolutePath().normalize());

        // Maven 4 automatic subproject discovery (no <subprojects> list, empty <parent/>)
        var autoRoot = dir.resolve("m4-auto");
        var autoChild = autoRoot.resolve("service");
        Files.createDirectories(autoChild);
        Files.writeString(autoRoot.resolve("pom.xml"), "<project><packaging>pom</packaging></project>");
        Files.writeString(autoChild.resolve("pom.xml"), "<project><parent/><artifactId>service</artifactId></project>");

        assertThat(BuildModelLoader.findBuildRoot(autoChild).rootDir())
                .isEqualTo(autoRoot.toAbsolutePath().normalize());

        // Explicit empty <relativePath/> opts out of parent directory aggregation
        var detachedChild = autoRoot.resolve("detached");
        Files.createDirectories(detachedChild);
        Files.writeString(
                detachedChild.resolve("pom.xml"),
                "<project><parent><relativePath/></parent><artifactId>detached</artifactId></project>");
        assertThat(BuildModelLoader.findBuildRoot(detachedChild).rootDir())
                .isEqualTo(detachedChild.toAbsolutePath().normalize());

        // Dual Gradle + Maven at the same root prefers Gradle for backward compatibility
        var dual = dir.resolve("dual");
        Files.createDirectories(dual);
        Files.writeString(dual.resolve("build.gradle"), "");
        Files.writeString(dual.resolve("pom.xml"), "<project/>");
        assertThat(BuildModelLoader.findBuildRoot(dual).system()).isEqualTo(BuildModelLoader.BuildSystem.GRADLE);
    }

    @Test
    void parsesMaven3ReactorExclusionsCompilerArgsAndAutoDiscoveredProcessors(@TempDir Path dir) throws IOException {
        var repo = dir.resolve("m2");
        var root = dir.resolve("proj");
        var coreJava = root.resolve("core/src/main/java");
        var coreTest = root.resolve("core/src/test/java");
        var appJava = root.resolve("app/src/main/java");
        var appTest = root.resolve("app/src/test/java");
        var legacyJava = root.resolve("legacy/src/main/java");
        var genProto = root.resolve("app/target/generated-sources/protobuf");
        var genApt = root.resolve("app/target/generated-sources/annotations");
        for (var d : new Path[] {coreJava, coreTest, appJava, appTest, legacyJava, genProto, genApt}) {
            Files.createDirectories(d);
            Files.writeString(d.resolve("Stub.java"), "class Stub {}");
        }

        // Create fake local-repo jars: plain lib + annotation processor jar (with Processor service entry)
        var jspecifyJar = repo.resolve("org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar");
        var apJar = repo.resolve("org/projectlombok/lombok/1.18.42/lombok-1.18.42.jar");
        var junitJar = repo.resolve("org/junit/jupiter/junit-jupiter-api/5.11.4/junit-jupiter-api-5.11.4.jar");
        writeJar(jspecifyJar, false);
        writeJar(apJar, true);
        writeJar(junitJar, false);

        var effPom = """
                <projects>
                  <project>
                    <groupId>com.example</groupId>
                    <artifactId>root</artifactId>
                    <version>1.0.0</version>
                    <packaging>pom</packaging>
                    <build><directory>%s</directory></build>
                  </project>
                  <project>
                    <groupId>com.example</groupId>
                    <artifactId>core</artifactId>
                    <version>1.0.0</version>
                    <packaging>jar</packaging>
                    <distributionManagement>
                      <repository><id>central</id><url>https://example.invalid</url></repository>
                    </distributionManagement>
                    <properties>
                      <maven.compiler.release>21</maven.compiler.release>
                      <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                    </properties>
                    <build>
                      <directory>%s</directory>
                      <sourceDirectory>%s</sourceDirectory>
                      <testSourceDirectory>%s</testSourceDirectory>
                    </build>
                  </project>
                  <project>
                    <groupId>com.example</groupId>
                    <artifactId>app</artifactId>
                    <version>1.0.0</version>
                    <packaging>jar</packaging>
                    <build>
                      <directory>%s</directory>
                      <sourceDirectory>%s</sourceDirectory>
                      <testSourceDirectory>%s</testSourceDirectory>
                      <plugins>
                        <plugin>
                          <groupId>org.apache.maven.plugins</groupId>
                          <artifactId>maven-compiler-plugin</artifactId>
                          <configuration>
                            <release>21</release>
                            <parameters>true</parameters>
                            <compilerArgs>
                              <arg>-Werror</arg>
                              <arg>-Acustom.opt=1</arg>
                              <arg>--add-exports</arg>
                              <arg>java.base/sun.nio.ch=ALL-UNNAMED</arg>
                            </compilerArgs>
                          </configuration>
                        </plugin>
                        <plugin>
                          <groupId>org.springframework.boot</groupId>
                          <artifactId>spring-boot-maven-plugin</artifactId>
                          <configuration>
                            <mainClass>demo.Application</mainClass>
                          </configuration>
                        </plugin>
                      </plugins>
                    </build>
                  </project>
                  <project>
                    <groupId>com.example</groupId>
                    <artifactId>legacy</artifactId>
                    <version>1.0.0</version>
                    <packaging>jar</packaging>
                    <build>
                      <directory>%s</directory>
                      <sourceDirectory>%s</sourceDirectory>
                    </build>
                  </project>
                </projects>
                """.formatted(
                        root.resolve("target"),
                        root.resolve("core/target"),
                        coreJava,
                        coreTest,
                        root.resolve("app/target"),
                        appJava,
                        appTest,
                        root.resolve("legacy/target"),
                        legacyJava);

        var treeTgf = """
                1 com.example:root:pom:1.0.0
                #
                2 com.example:core:jar:1.0.0
                3 org.jspecify:jspecify:jar:1.0.0:compile
                #
                2 3 compile
                4 com.example:app:jar:1.0.0
                5 com.example:core:jar:1.0.0:compile
                6 com.example:core:test-jar:tests:1.0.0:test
                7 org.jspecify:jspecify:jar:1.0.0:compile
                8 org.projectlombok:lombok:jar:1.18.42:provided (optional)
                9 org.junit.jupiter:junit-jupiter-api:jar:5.11.4:test
                #
                4 5 compile
                10 com.example:legacy:jar:1.0.0
                11 com.example:core:jar:1.0.0:compile
                #
                10 11 compile
                """;

        var parsed = MavenModelParser.parse(root, effPom, treeTgf, repo, Set.of(":legacy"));
        assertThat(parsed.missingExternalDeps()).isEmpty();
        assertThat(parsed.missingApDeps()).isEmpty();

        var model = parsed.model();
        assertThat(model.usedByExcluded()).containsExactly(":core");
        assertThat(model.mainClasses()).containsExactly("demo.Application");
        assertThat(model.units()).extracting(UnitModel::unitId).doesNotContain(":legacy/main");

        var coreMain = findUnit(model.units(), ":core/main");
        assertThat(coreMain.isLibrary()).isTrue();
        assertThat(coreMain.release()).isEqualTo(21);
        assertThat(coreMain.classpath()).containsExactly(jspecifyJar);

        var appMain = findUnit(model.units(), ":app/main");
        assertThat(appMain.isLibrary()).isFalse();
        assertThat(appMain.dependencies()).containsExactly(":core/main");
        assertThat(appMain.classpath()).containsExactlyInAnyOrder(jspecifyJar, apJar);
        assertThat(appMain.annotationProcessorPath()).containsExactly(apJar);
        assertThat(appMain.compilerArgs())
                .containsExactly("-parameters", "-Acustom.opt=1", "--add-exports", "java.base/sun.nio.ch=ALL-UNNAMED")
                .doesNotContain("-Werror");
        assertThat(appMain.generatedDirs())
                .containsExactly(genProto.toAbsolutePath().normalize());

        var appTestUnit = findUnit(model.units(), ":app/test");
        assertThat(appTestUnit.isTest()).isTrue();
        assertThat(appTestUnit.dependencies()).containsExactlyInAnyOrder(":app/main", ":core/main", ":core/test");
        assertThat(appTestUnit.classpath()).containsExactlyInAnyOrder(jspecifyJar, apJar, junitJar);
    }

    @Test
    void parsesMaven4SourcesMultiReleaseAndProcessorDependencyTypes(@TempDir Path dir) throws IOException {
        var repo = dir.resolve("m2");
        var root = dir.resolve("m4proj");
        var mainJava = root.resolve("src/main/java");
        var extraJava = root.resolve("src/extra/java");
        var java21Dir = root.resolve("src/main/java21");
        var testJava = root.resolve("src/test/java");
        for (var d : new Path[] {mainJava, extraJava, java21Dir, testJava}) {
            Files.createDirectories(d);
            Files.writeString(d.resolve("Stub.java"), "class Stub {}");
        }

        var procJar = repo.resolve("org/mapstruct/mapstruct-processor/1.6.3/mapstruct-processor-1.6.3.jar");
        var lombokJar = repo.resolve("org/projectlombok/lombok/1.18.42/lombok-1.18.42.jar");
        writeJar(procJar, true);
        writeJar(lombokJar, true);

        // Single-module Maven 4 effective-pom has <project> directly at the root (no <projects> wrapper)
        var effPom = """
                <project xmlns="http://maven.apache.org/POM/4.1.0">
                  <modelVersion>4.1.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>m4-single</artifactId>
                  <version>2.0.0</version>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                  <build>
                    <directory>%s</directory>
                    <sourceDirectory>%s</sourceDirectory>
                    <testSourceDirectory>%s</testSourceDirectory>
                    <sources>
                      <source />
                      <source>
                        <directory>%s</directory>
                      </source>
                      <source>
                        <scope>main</scope>
                        <lang>java</lang>
                        <targetVersion>21</targetVersion>
                        <directory>%s</directory>
                      </source>
                      <source>
                        <scope>test</scope>
                      </source>
                    </sources>
                  </build>
                </project>
                """.formatted(root.resolve("target"), mainJava, testJava, extraJava, java21Dir);

        var treeTgf = """
                1 com.example:m4-single:jar:2.0.0
                2 org.mapstruct:mapstruct-processor:processor:1.6.3:compile
                3 org.projectlombok:lombok:classpath-processor:1.18.42:compile
                #
                1 2 compile
                1 3 compile
                """;

        var parsed = MavenModelParser.parse(root, effPom, treeTgf, repo, Set.of());
        assertThat(parsed.missingExternalDeps()).isEmpty();
        assertThat(parsed.missingApDeps()).isEmpty();

        var mainUnit = findUnit(parsed.model().units(), ":/main");
        assertThat(mainUnit.release()).isEqualTo(17);
        assertThat(mainUnit.javaDirs())
                .containsExactlyInAnyOrder(
                        mainJava.toAbsolutePath().normalize(),
                        extraJava.toAbsolutePath().normalize());
        assertThat(mainUnit.annotationProcessorPath()).containsExactlyInAnyOrder(procJar, lombokJar);
        // processor-only jar stays off compile classpath; classpath-processor jar goes on both
        assertThat(mainUnit.classpath()).containsExactly(lombokJar);

        var mrUnit = findUnit(parsed.model().units(), ":/java21");
        assertThat(mrUnit.release()).isEqualTo(21);
        assertThat(mrUnit.javaDirs()).containsExactly(java21Dir.toAbsolutePath().normalize());
        assertThat(mrUnit.dependencies()).containsExactly(":/main");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void loadsCachesAndAnalyzesMavenProjectViaWrapperWithoutLeakingJakiriEnv(@TempDir Path dir) throws IOException {
        var proj = dir.resolve("maven-app");
        var srcDir = proj.resolve("src/main/java/demo");
        var cacheDir = dir.resolve("cache");
        var markerFile = dir.resolve("invocations.log");
        Files.createDirectories(srcDir);
        Files.writeString(proj.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        Files.writeString(srcDir.resolve("App.java"), """
                package demo;

                public class App {
                    public static void main(String[] args) {}

                    private static void deadMethod() {}
                }
                """);

        // Stub ./mvnw that writes a valid effective-pom.xml + tree.tgf and rejects leaked JAKIRI_* vars.
        var mvnw = proj.resolve("mvnw");
        Files.writeString(mvnw, """
                #!/bin/sh
                set -eu
                if env | grep -qi '^JAKIRI_'; then
                  echo "JAKIRI env leaked!" >&2
                  exit 42
                fi
                echo "run" >> "%s"
                out_pom=""
                out_tree=""
                for arg in "$@"; do
                  case "$arg" in
                    -Doutput=*) out_pom="${arg#-Doutput=}" ;;
                    -DoutputFile=*) out_tree="${arg#-DoutputFile=}" ;;
                  esac
                done
                cat <<'XML' > "$out_pom"
                <project>
                  <groupId>demo</groupId>
                  <artifactId>maven-app</artifactId>
                  <version>1.0.0</version>
                  <properties><maven.compiler.release>21</maven.compiler.release></properties>
                  <build>
                    <directory>%s</directory>
                    <sourceDirectory>%s</sourceDirectory>
                    <testSourceDirectory>%s</testSourceDirectory>
                  </build>
                </project>
                XML
                cat <<'TGF' > "$out_tree"
                1 demo:maven-app:jar:1.0.0
                #
                TGF
                """.formatted(
                markerFile, proj.resolve("target"), proj.resolve("src/main/java"), proj.resolve("src/test/java")));
        assertThat(mvnw.toFile().setExecutable(true)).isTrue();

        var prevCache = System.getProperty("jakiri.cacheDir");
        var prevNoCache = System.getProperty("jakiri.noCache");
        try {
            System.setProperty("jakiri.cacheDir", cacheDir.toString());
            System.setProperty("jakiri.noCache", "false");

            var first = MavenModelLoader.loadFromMaven(proj, Set.of());
            var second = MavenModelLoader.loadFromMaven(proj, Set.of());

            assertThat(Files.readAllLines(markerFile)).hasSize(1);
            assertThat(second.units()).hasSize(1);
            assertThat(first.units()).hasSize(1);

            var report = Analyzer.analyze(first, Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of())
                    .report();
            assertThat(report.findings()).hasSize(1);
            assertThat(report.findings().getFirst().message()).contains("deadMethod");
        } finally {
            restoreProp("jakiri.cacheDir", prevCache);
            restoreProp("jakiri.noCache", prevNoCache);
        }
    }

    @Test
    void reportsInvalidXmlAndMissingLocalRepoArtifactsClearly(@TempDir Path dir) {
        assertThatThrownBy(() -> MavenModelParser.parse(dir, "<not-valid", "", dir, Set.of()))
                .isInstanceOf(ToolError.class)
                .hasMessageContaining("invalid XML");
    }

    private static UnitModel findUnit(List<UnitModel> units, String unitId) {
        return units.stream()
                .filter(u -> u.unitId().equals(unitId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing unit " + unitId));
    }

    private static void writeJar(Path jarPath, boolean hasProcessorService) throws IOException {
        Files.createDirectories(jarPath.getParent());
        try (var jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            if (hasProcessorService) {
                jos.putNextEntry(new JarEntry("META-INF/services/javax.annotation.processing.Processor"));
                jos.write("demo.FakeProcessor\n".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }

    private static void restoreProp(String key, @Nullable String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }
}
