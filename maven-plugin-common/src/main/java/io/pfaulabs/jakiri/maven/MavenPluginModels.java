package io.pfaulabs.jakiri.maven;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Shared immutable data models bridged between Maven 3 / Maven 4 adapters and the jakiri engine.
 */
@UtilityClass
public final class MavenPluginModels {
    /**
     * Minimal XML tree representation decoupling shared plugin-configuration extraction from
     * Plexus {@code Xpp3Dom} (Maven 3) and {@code org.apache.maven.api.xml.XmlNode} (Maven 4).
     */
    public record XmlElement(String name, @Nullable String value, List<XmlElement> children) {
        @Nullable XmlElement child(String tag) {
            for (var c : children) {
                if (c.name().equals(tag)) {
                    return c;
                }
            }
            return null;
        }

        List<XmlElement> children(String tag) {
            return children.stream().filter(c -> c.name().equals(tag)).toList();
        }

        @Nullable String childText(String tag) {
            var c = child(tag);
            if (c == null || c.value() == null || c.value().isBlank()) {
                return null;
            }
            return c.value().trim();
        }
    }

    public record ExecutionData(
            @Nullable String id,
            List<String> goals,
            @Nullable XmlElement configuration) {}

    public record PluginData(@Nullable XmlElement configuration, List<ExecutionData> executions) {}

    public record Coord(
            String groupId,
            String artifactId,
            String type,
            @Nullable String classifier,
            String version) {
        public String gav() {
            return groupId + ":" + artifactId + ":" + version;
        }
    }

    public record CompileOverlay(
            String id,
            List<String> sourceRoots,
            @Nullable Integer release,
            @Nullable String source,
            @Nullable String target,
            List<String> compilerArgs) {}

    public record ResolvedOverlay(CompileOverlay overlay, List<Path> sourceDirs) {}

    public record CompilerConfig(
            @Nullable Integer release,
            @Nullable String source,
            @Nullable String target,
            @Nullable Integer testRelease,
            @Nullable String testSource,
            @Nullable String testTarget,
            String encoding,
            @Nullable String proc,
            List<String> mainArgs,
            List<String> testArgs,
            List<Coord> mainApPaths,
            List<Coord> testApPaths) {}

    public record ProjectVariant(String projectPath, String variant) {}

    public record ResolvedUnitDeps(
            List<Path> classpath,
            List<Path> apPath,
            List<String> reactorDeps,
            List<ProjectVariant> projectVariants,
            List<String> externalArtifacts) {}

    public record CollectedReactor(Path rootDir, List<ModuleData> modules) {}

    @Builder
    public record UnitData(
            String sourceSet,
            List<Path> javaDirs,
            List<Path> generatedDirs,
            List<Path> otherSourceDirs,
            List<Path> otherClassesDirs,
            List<Path> resourceDirs,
            List<Path> classpath,
            List<Path> annotationProcessorPath,
            List<String> dependencies,
            List<ProjectVariant> projectVariants,
            List<String> externalArtifacts,
            @Nullable List<String> testSelections,
            @Nullable Integer release,
            @Nullable String sourceCompatibility,
            @Nullable String targetCompatibility,
            String encoding,
            List<String> compilerArgs) {}

    @Builder
    public record ModuleData(
            String projectPath,
            String artifactId,
            Path buildDir,
            boolean isLibrary,
            List<String> mainClasses,
            List<String> projectDependencies,
            List<String> exposedProjects,
            Map<String, List<Path>> artifacts,
            List<UnitData> units) {}
}
