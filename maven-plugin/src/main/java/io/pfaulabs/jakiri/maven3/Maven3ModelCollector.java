package io.pfaulabs.jakiri.maven3;

import io.pfaulabs.jakiri.api.RuntimeFiles;
import io.pfaulabs.jakiri.maven.MavenMetadataExtractor;
import io.pfaulabs.jakiri.maven.MavenPluginModels.CollectedReactor;
import io.pfaulabs.jakiri.maven.MavenPluginModels.Coord;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedUnitDeps;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import io.pfaulabs.jakiri.maven.TestSelectionReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.DefaultDependencyResolutionRequest;
import org.apache.maven.project.DependencyResolutionException;
import org.apache.maven.project.DependencyResolutionResult;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.ProjectDependenciesResolver;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.resolution.DependencyRequest;
import org.jspecify.annotations.Nullable;

/// Collects a normalized whole-reactor model directly from Maven 3's [MavenSession] and
/// [ProjectDependenciesResolver] without requiring prior `mvn install`.
@UtilityClass
final class Maven3ModelCollector {
    private static final Set<String> MAIN_SCOPES = Set.of("compile", "provided", "system");
    private static final Set<String> TEST_SCOPES = Set.of("compile", "provided", "runtime", "test", "system");
    private static final Set<String> JAR_LIKE_EXTENSIONS = Set.of("jar", "bundle", "eclipse-plugin", "maven-plugin");

    private record ReactorEntry(MavenProject project, String projectPath, Path baseDir, Path buildDir) {}

    static CollectedReactor collect(
            MavenSession session, ProjectDependenciesResolver resolver, RepositorySystem repoSystem)
            throws MojoExecutionException {
        var topProject = session.getTopLevelProject();
        var rootDir = RuntimeFiles.canonicalize(topProject.getBasedir().toPath());
        var projects = session.getProjects();
        if (projects == null || projects.isEmpty()) {
            projects = List.of(topProject);
        }

        var entriesByGa = new TreeMap<String, ReactorEntry>();
        var orderedEntries = new ArrayList<ReactorEntry>(projects.size());
        for (var project : projects) {
            var baseDir = RuntimeFiles.canonicalize(project.getBasedir().toPath());
            var buildDir = MavenMetadataExtractor.resolveBuildDir(
                    baseDir, project.getBuild() != null ? project.getBuild().getDirectory() : null);
            var projectPath = MavenMetadataExtractor.toProjectPath(rootDir, baseDir, project.getArtifactId());
            var entry = new ReactorEntry(project, projectPath, baseDir, buildDir);
            entriesByGa.put(project.getGroupId() + ":" + project.getArtifactId(), entry);
            orderedEntries.add(entry);
        }

        var apCache = new TreeMap<Path, Boolean>();
        var modules = new ArrayList<ModuleData>(orderedEntries.size());
        for (var entry : orderedEntries) {
            modules.add(buildModule(
                    rootDir, entry, entriesByGa, session.getRepositorySession(), resolver, repoSystem, apCache));
        }
        return new CollectedReactor(rootDir, List.copyOf(modules));
    }

    private static ModuleData buildModule(
            Path rootDir,
            ReactorEntry entry,
            Map<String, ReactorEntry> entriesByGa,
            RepositorySystemSession repoSession,
            ProjectDependenciesResolver resolver,
            RepositorySystem repoSystem,
            Map<Path, Boolean> apCache)
            throws MojoExecutionException {
        var proj = entry.project();
        var plugins = extractPlugins(proj);
        var props = extractProperties(proj);
        var managedVersions = extractManagedVersions(proj);
        var compiler = MavenMetadataExtractor.parseCompilerConfig(plugins, props, managedVersions);
        var mainClasses = MavenMetadataExtractor.extractMainClasses(plugins, props);
        var dist = proj.getDistributionManagement();
        var hasDistRepo = dist != null && (dist.getRepository() != null || dist.getSnapshotRepository() != null);
        var isLibrary = MavenMetadataExtractor.detectIsLibrary(proj.getPackaging(), plugins, hasDistRepo)
                || MavenMetadataExtractor.isPublishedFromProfile(
                        rootDir, entry.baseDir(), proj.getPackaging(), plugins, props);

        var projectDeps = new TreeSet<String>();
        var finalName = proj.getBuild() != null ? proj.getBuild().getFinalName() : null;
        var artifacts = MavenMetadataExtractor.collectModuleArtifacts(entry.buildDir(), finalName);
        var units = new ArrayList<UnitData>();

        if (!Objects.equals(proj.getPackaging(), "pom")) {
            var skipApGen = !"none".equalsIgnoreCase(compiler.proc());

            var mainDirs = splitSourceRoots(
                    proj.getCompileSourceRoots(),
                    entry.buildDir(),
                    entry.buildDir().resolve("generated-sources"),
                    skipApGen);
            var mainOther = MavenMetadataExtractor.collectSiblingNonJavaDirs(entry.baseDir(), "main");
            var mainResources = collectResourceDirs(proj.getResources(), entry.baseDir());
            var hasMain =
                    MavenMetadataExtractor.hasAnySources(mainDirs.javaDirs(), mainDirs.generatedDirs(), mainOther);
            var activeOverlays = MavenMetadataExtractor.resolveActiveOverlays(
                    entry.baseDir(), MavenMetadataExtractor.extractMainCompileOverlays(plugins, props), Set.of());
            var hasOverlays = !activeOverlays.isEmpty();

            var testDirs = splitSourceRoots(
                    proj.getTestCompileSourceRoots(),
                    entry.buildDir(),
                    entry.buildDir().resolve("generated-test-sources"),
                    skipApGen);
            var testOther = MavenMetadataExtractor.collectSiblingNonJavaDirs(entry.baseDir(), "test");
            var hasTest =
                    MavenMetadataExtractor.hasAnySources(testDirs.javaDirs(), testDirs.generatedDirs(), testOther);

            if (!hasMain && !mainResources.isEmpty()) {
                units.add(MavenMetadataExtractor.buildResourceOnlyMainUnit(mainResources, compiler.encoding()));
            }
            if (hasMain || hasOverlays || hasTest) {
                var resolvedGraph = resolveProjectDependencies(proj, entriesByGa, repoSession, resolver);

                if (hasMain || hasOverlays) {
                    var mainDeps = resolveUnitDeps(
                            entry,
                            entriesByGa,
                            resolvedGraph,
                            MAIN_SCOPES,
                            compiler.mainApPaths(),
                            compiler.proc(),
                            repoSession,
                            repoSystem,
                            apCache,
                            projectDeps);
                    if (hasMain) {
                        units.add(MavenMetadataExtractor.buildMainUnit(
                                entry.buildDir(),
                                mainDirs.javaDirs(),
                                mainDirs.generatedDirs(),
                                mainOther,
                                mainResources,
                                mainDeps,
                                compiler));
                    }
                    var usedSourceSets = new TreeSet<>(Set.of("main", "test"));
                    units.addAll(MavenMetadataExtractor.buildOverlayUnits(
                            entry.projectPath(),
                            hasMain,
                            activeOverlays,
                            usedSourceSets,
                            mainDeps,
                            compiler.encoding()));
                }

                if (hasTest) {
                    var testDeps = resolveUnitDeps(
                            entry,
                            entriesByGa,
                            resolvedGraph,
                            TEST_SCOPES,
                            compiler.testApPaths(),
                            compiler.proc(),
                            repoSession,
                            repoSystem,
                            apCache,
                            projectDeps);
                    units.add(MavenMetadataExtractor.buildTestUnit(
                            entry.projectPath(),
                            entry.buildDir(),
                            hasMain,
                            testDirs.javaDirs(),
                            testDirs.generatedDirs(),
                            testOther,
                            collectResourceDirs(proj.getTestResources(), entry.baseDir()),
                            testDeps,
                            compiler,
                            TestSelectionReader.read(rootDir, entry.baseDir(), plugins)));
                }
            }
        }

        return ModuleData.builder()
                .projectPath(entry.projectPath())
                .artifactId(proj.getArtifactId())
                .buildDir(entry.buildDir())
                .isLibrary(isLibrary)
                .mainClasses(mainClasses)
                .projectDependencies(List.copyOf(projectDeps))
                .exposedProjects(exposedProjects(proj, entriesByGa))
                .artifacts(artifacts)
                .units(List.copyOf(units))
                .build();
    }

    private static List<String> exposedProjects(MavenProject project, Map<String, ReactorEntry> entriesByGa) {
        var exposed = new TreeSet<String>();
        for (var dep : project.getDependencies()) {
            var sibling = entriesByGa.get(dep.getGroupId() + ":" + dep.getArtifactId());
            if (sibling != null
                    && MavenMetadataExtractor.isExposingScope(dep.getScope())
                    && !Objects.equals(dep.getType(), "test-jar")
                    && !Objects.equals(dep.getClassifier(), "tests")) {
                exposed.add(sibling.projectPath());
            }
        }
        return List.copyOf(exposed);
    }

    private static DependencyResolutionResult resolveProjectDependencies(
            MavenProject project,
            Map<String, ReactorEntry> entriesByGa,
            RepositorySystemSession repoSession,
            ProjectDependenciesResolver resolver)
            throws MojoExecutionException {
        var req = new DefaultDependencyResolutionRequest(project, repoSession);
        req.setResolutionFilter((node, parents) -> {
            var dep = node.getDependency();
            if (dep == null) {
                return true;
            }
            var art = dep.getArtifact();
            return !entriesByGa.containsKey(art.getGroupId() + ":" + art.getArtifactId());
        });
        try {
            return resolver.resolve(req);
        } catch (DependencyResolutionException e) {
            var partial = e.getResult();
            if (partial != null && !hasNonReactorResolutionErrors(partial, entriesByGa)) {
                return partial;
            }
            throw new MojoExecutionException(
                    "failed to resolve dependencies for " + project.getId() + ": " + e.getMessage(), e);
        }
    }

    private static boolean hasNonReactorResolutionErrors(
            DependencyResolutionResult result, Map<String, ReactorEntry> entriesByGa) {
        if (!result.getCollectionErrors().isEmpty()) {
            return true;
        }
        for (var dep : result.getUnresolvedDependencies()) {
            var art = dep.getArtifact();
            if (!dep.isOptional() && !entriesByGa.containsKey(art.getGroupId() + ":" + art.getArtifactId())) {
                return true;
            }
        }
        return false;
    }

    private static ResolvedUnitDeps resolveUnitDeps(
            ReactorEntry entry,
            Map<String, ReactorEntry> entriesByGa,
            DependencyResolutionResult resolvedGraph,
            Set<String> allowedScopes,
            List<Coord> explicitApCoords,
            @Nullable String procMode,
            RepositorySystemSession repoSession,
            RepositorySystem repoSystem,
            Map<Path, Boolean> apCache,
            Set<String> outProjectDeps)
            throws MojoExecutionException {
        var artifacts = new ArrayList<Artifact>();
        var ap = new LinkedHashSet<Path>();
        var reactorDeps = new TreeSet<String>();
        var variantKeys = new TreeMap<String, ProjectVariant>();
        var externalArtifacts = new TreeSet<String>();

        var allDeps = new ArrayList<org.eclipse.aether.graph.Dependency>();
        var rootNode = resolvedGraph.getDependencyGraph();
        if (rootNode != null) {
            collectGraphDependencies(rootNode, allDeps);
        } else {
            allDeps.addAll(resolvedGraph.getDependencies());
        }

        for (var dep : allDeps) {
            if (!allowedScopes.contains(dep.getScope())) {
                continue;
            }
            var art = dep.getArtifact();
            var ga = art.getGroupId() + ":" + art.getArtifactId();
            var sibling = entriesByGa.get(ga);
            if (sibling != null) {
                MavenMetadataExtractor.recordSiblingReactorDep(
                        entry.projectPath(),
                        sibling.projectPath(),
                        art.getGroupId() + ":" + art.getArtifactId() + ":" + art.getVersion(),
                        isTestArtifact(art),
                        outProjectDeps,
                        reactorDeps,
                        variantKeys,
                        externalArtifacts);
                continue;
            }

            externalArtifacts.add(art.getGroupId() + ":" + art.getArtifactId() + ":" + art.getVersion());
            artifacts.add(art);
        }
        var cp = jars(artifacts);

        if (!"none".equalsIgnoreCase(procMode)) {
            if (!explicitApCoords.isEmpty()) {
                for (var apCoord : explicitApCoords) {
                    externalArtifacts.add(apCoord.gav());
                }
                ap.addAll(resolveAnnotationProcessorPaths(entry.project(), explicitApCoords, repoSession, repoSystem));
            } else {
                MavenMetadataExtractor.scanClasspathAnnotationProcessors(cp, apCache, ap);
            }
        }

        return new ResolvedUnitDeps(
                List.copyOf(cp),
                List.copyOf(ap),
                List.copyOf(reactorDeps),
                List.copyOf(variantKeys.values()),
                List.copyOf(externalArtifacts));
    }

    /// The files of the artifacts in the order that Maven has them in, which decides which processor runs first and
    /// which of two classes with the same name counts.
    static Set<Path> jars(List<Artifact> artifacts) {
        var jars = new LinkedHashSet<Path>();
        for (var artifact : artifacts) {
            var file = artifact.getFile();
            if (file != null && file.isFile() && isJarLike(artifact)) {
                jars.add(file.toPath().toAbsolutePath().normalize());
            }
        }
        return jars;
    }

    private static void collectGraphDependencies(DependencyNode node, List<org.eclipse.aether.graph.Dependency> out) {
        var dep = node.getDependency();
        if (dep != null) {
            out.add(dep);
        }
        for (var child : node.getChildren()) {
            collectGraphDependencies(child, out);
        }
    }

    private static List<Path> resolveAnnotationProcessorPaths(
            MavenProject project, List<Coord> coords, RepositorySystemSession repoSession, RepositorySystem repoSystem)
            throws MojoExecutionException {
        var deps = new ArrayList<org.eclipse.aether.graph.Dependency>(coords.size());
        for (var coord : coords) {
            var ext = coord.type().equals("pom") || coord.type().equals("zip") ? coord.type() : "jar";
            var aetherArtifact =
                    new DefaultArtifact(coord.groupId(), coord.artifactId(), coord.classifier(), ext, coord.version());
            deps.add(new org.eclipse.aether.graph.Dependency(aetherArtifact, "runtime"));
        }
        var collectReq = new CollectRequest(deps, null, project.getRemoteProjectRepositories());
        var depReq = new DependencyRequest(collectReq, (node, parents) -> {
            var d = node.getDependency();
            return d == null
                    || (!d.isOptional()
                            && !Objects.equals(d.getScope(), "test")
                            && !Objects.equals(d.getScope(), "provided"));
        });
        try {
            var res = repoSystem.resolveDependencies(repoSession, depReq);
            return List.copyOf(jars(
                    res.getArtifactResults().stream().map(r -> r.getArtifact()).toList()));
        } catch (org.eclipse.aether.resolution.DependencyResolutionException e) {
            throw new MojoExecutionException("failed to resolve annotationProcessorPaths: " + e.getMessage(), e);
        }
    }

    private record SplitRoots(List<Path> javaDirs, List<Path> generatedDirs) {}

    private static SplitRoots splitSourceRoots(
            List<String> rawRoots, Path buildDir, Path generatedBase, boolean skipApGen) {
        var javaDirs = new TreeSet<Path>();
        var genDirs = new TreeSet<Path>();
        var normBuild = buildDir.toAbsolutePath().normalize();
        for (var raw : rawRoots) {
            if (raw.isBlank()) {
                continue;
            }
            var p = Path.of(raw).toAbsolutePath().normalize();
            if (p.startsWith(normBuild)) {
                if (MavenMetadataExtractor.isSkippedApDir(p, skipApGen)) {
                    continue;
                }
                genDirs.add(p);
            } else {
                javaDirs.add(p);
            }
        }
        genDirs.addAll(MavenMetadataExtractor.collectGeneratedDirs(generatedBase, skipApGen));
        return new SplitRoots(List.copyOf(javaDirs), List.copyOf(genDirs));
    }

    private static List<Path> collectResourceDirs(List<Resource> resources, Path baseDir) {
        var dirs = new TreeSet<Path>();
        for (var res : resources) {
            var dir = res.getDirectory();
            if (dir != null && !dir.isBlank()) {
                var resolved = baseDir.resolve(dir).toAbsolutePath().normalize();
                if (Files.isDirectory(resolved)) {
                    dirs.add(resolved);
                }
            }
        }
        return List.copyOf(dirs);
    }

    private static Map<String, PluginData> extractPlugins(MavenProject project) {
        var map = new TreeMap<String, PluginData>();
        for (var plugin : project.getBuildPlugins()) {
            var g = plugin.getGroupId() != null ? plugin.getGroupId() : "org.apache.maven.plugins";
            var a = plugin.getArtifactId();
            if (a == null) {
                continue;
            }
            map.put(g + ":" + a, toPluginData(plugin));
        }
        return map;
    }

    private static PluginData toPluginData(Plugin plugin) {
        var topCfg = toXmlElement(plugin.getConfiguration());
        var execs = new ArrayList<ExecutionData>();
        for (var exec : plugin.getExecutions()) {
            execs.add(new ExecutionData(
                    exec.getId(),
                    exec.getGoals() != null ? List.copyOf(exec.getGoals()) : List.of(),
                    toXmlElement(exec.getConfiguration())));
        }
        return new PluginData(topCfg, List.copyOf(execs));
    }

    private static @Nullable XmlElement toXmlElement(@Nullable Object raw) {
        if (!(raw instanceof Xpp3Dom dom)) {
            return null;
        }
        var children = new ArrayList<XmlElement>();
        for (var c : dom.getChildren()) {
            var converted = toXmlElement(c);
            if (converted != null) {
                children.add(converted);
            }
        }
        return new XmlElement(dom.getName(), dom.getValue(), List.copyOf(children));
    }

    private static Map<String, String> extractProperties(MavenProject project) {
        var map = new TreeMap<String, String>();
        var props = project.getProperties();
        if (props != null) {
            for (var name : props.stringPropertyNames()) {
                var val = props.getProperty(name);
                if (val != null) {
                    map.put(name, val);
                }
            }
        }
        return map;
    }

    private static Map<String, String> extractManagedVersions(MavenProject project) {
        var versions = new TreeMap<String, String>();
        var dm = project.getDependencyManagement();
        if (dm != null) {
            collectDepVersions(dm.getDependencies(), versions);
        }
        collectDepVersions(project.getDependencies(), versions);
        return versions;
    }

    private static void collectDepVersions(@Nullable List<Dependency> deps, Map<String, String> out) {
        if (deps == null) {
            return;
        }
        for (var d : deps) {
            if (d.getGroupId() != null && d.getArtifactId() != null && d.getVersion() != null) {
                out.put(d.getGroupId() + ":" + d.getArtifactId(), d.getVersion());
            }
        }
    }

    private static boolean isTestArtifact(Artifact art) {
        return Objects.equals(art.getProperty("type", ""), "test-jar") || Objects.equals(art.getClassifier(), "tests");
    }

    private static boolean isJarLike(Artifact art) {
        var ext = art.getExtension();
        if (JAR_LIKE_EXTENSIONS.contains(ext)) {
            return true;
        }
        var file = art.getFile();
        return file != null && file.getName().endsWith(".jar");
    }
}
