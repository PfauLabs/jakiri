package io.pfaulabs.jakiri.maven4;

import io.pfaulabs.jakiri.api.RuntimeFiles;
import io.pfaulabs.jakiri.maven.MavenMetadataExtractor;
import io.pfaulabs.jakiri.maven.MavenPluginModels.CollectedReactor;
import io.pfaulabs.jakiri.maven.MavenPluginModels.CompileOverlay;
import io.pfaulabs.jakiri.maven.MavenPluginModels.Coord;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedOverlay;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ResolvedUnitDeps;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import io.pfaulabs.jakiri.maven.TestSelectionReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;
import org.apache.maven.api.ArtifactCoordinates;
import org.apache.maven.api.Dependency;
import org.apache.maven.api.JavaPathType;
import org.apache.maven.api.Language;
import org.apache.maven.api.PathScope;
import org.apache.maven.api.Project;
import org.apache.maven.api.ProjectScope;
import org.apache.maven.api.Session;
import org.apache.maven.api.Type;
import org.apache.maven.api.model.Plugin;
import org.apache.maven.api.plugin.MojoException;
import org.apache.maven.api.services.ProjectManager;
import org.apache.maven.api.xml.XmlNode;
import org.jspecify.annotations.Nullable;

/// Collects a normalized whole-reactor model directly from Maven 4's native [Session],
/// [ProjectManager], and `PathScope`/`JavaPathType` APIs, including Maven 4
/// multi-release `<sources>` (`targetVersion`) and `processor` dependency types.
@UtilityClass
final class Maven4ModelCollector {
    private record ReactorEntry(Project project, String projectPath, Path baseDir, Path buildDir) {}

    private record ExternalDepItem(Dependency dep, boolean compile, boolean processor) {}

    static CollectedReactor collect(Session session) {
        var projects = session.getProjects();
        if (projects.isEmpty()) {
            throw new MojoException("Maven 4 session contains no projects");
        }
        var rootDir = RuntimeFiles.canonicalize(session.getRootDirectory());
        var projectManager = session.getService(ProjectManager.class);

        var entriesByGa = new TreeMap<String, ReactorEntry>();
        var orderedEntries = new ArrayList<ReactorEntry>(projects.size());
        for (var project : projects) {
            var baseDir = RuntimeFiles.canonicalize(project.getBasedir());
            var buildDir = MavenMetadataExtractor.resolveBuildDir(
                    baseDir, project.getBuild().getDirectory());
            var projectPath = MavenMetadataExtractor.toProjectPath(rootDir, baseDir, project.getArtifactId());
            var entry = new ReactorEntry(project, projectPath, baseDir, buildDir);
            entriesByGa.put(project.getGroupId() + ":" + project.getArtifactId(), entry);
            orderedEntries.add(entry);
        }

        var apCache = new TreeMap<Path, Boolean>();
        var modules = new ArrayList<ModuleData>(orderedEntries.size());
        for (var entry : orderedEntries) {
            modules.add(buildModule(rootDir, session, projectManager, entry, entriesByGa, apCache));
        }
        return new CollectedReactor(rootDir, List.copyOf(modules));
    }

    private static ModuleData buildModule(
            Path rootDir,
            Session session,
            ProjectManager projectManager,
            ReactorEntry entry,
            Map<String, ReactorEntry> entriesByGa,
            Map<Path, Boolean> apCache) {
        var proj = entry.project();
        var model = proj.getModel();
        var plugins = extractPlugins(proj);
        var props = extractProperties(session, proj);
        var managedVersions = extractManagedVersions(proj);
        var compiler = MavenMetadataExtractor.parseCompilerConfig(plugins, props, managedVersions);
        var mainClasses = MavenMetadataExtractor.extractMainClasses(plugins, props);
        var dist = model.getDistributionManagement();
        var hasDistRepo = dist != null && (dist.getRepository() != null || dist.getSnapshotRepository() != null);
        var packaging = proj.getPackaging().id();
        var isLibrary = MavenMetadataExtractor.detectIsLibrary(packaging, plugins, hasDistRepo)
                || MavenMetadataExtractor.isPublishedFromProfile(rootDir, entry.baseDir(), packaging, plugins, props);

        var projectDeps = new TreeSet<String>();
        var artifacts = MavenMetadataExtractor.collectModuleArtifacts(
                entry.buildDir(), proj.getBuild().getFinalName());
        var units = new ArrayList<UnitData>();

        if (!packaging.equals("pom")) {
            var skipApGen = !"none".equalsIgnoreCase(compiler.proc());
            var mainJava = new TreeSet<Path>();
            var mainGen = new TreeSet<Path>();
            var mainOther = new TreeSet<Path>();
            var mainResources = new TreeSet<Path>();
            var testJava = new TreeSet<Path>();
            var testGen = new TreeSet<Path>();
            var testOther = new TreeSet<Path>();
            var testResources = new TreeSet<Path>();
            var mrMainDirs = new TreeMap<Integer, Set<Path>>();
            var normBuild = entry.buildDir().toAbsolutePath().normalize();

            for (var sr : projectManager.getSourceRoots(proj)) {
                if (!sr.enabled()) {
                    continue;
                }
                var dir = sr.directory().toAbsolutePath().normalize();
                var isMain = sr.scope().equals(ProjectScope.MAIN);
                var isTest = sr.scope().equals(ProjectScope.TEST);
                var lang = sr.language();
                var langId = lang.id().toLowerCase(Locale.ROOT);
                if (lang.equals(Language.RESOURCES) || langId.equals("resources")) {
                    if (Files.isDirectory(dir)) {
                        if (isMain) {
                            mainResources.add(dir);
                        } else if (isTest) {
                            testResources.add(dir);
                        }
                    }
                } else if (lang.equals(Language.JAVA_FAMILY) || langId.equals("java")) {
                    var targetVer = sr.targetVersion()
                            .map(v -> MavenMetadataExtractor.parseInteger(v.toString()))
                            .orElse(null);
                    if (isMain && targetVer != null) {
                        mrMainDirs
                                .computeIfAbsent(targetVer, k -> new TreeSet<>())
                                .add(dir);
                    } else if (dir.startsWith(normBuild)) {
                        if (!MavenMetadataExtractor.isSkippedApDir(dir, skipApGen)) {
                            if (isMain) {
                                mainGen.add(dir);
                            } else if (isTest) {
                                testGen.add(dir);
                            }
                        }
                    } else if (isMain) {
                        mainJava.add(dir);
                    } else if (isTest) {
                        testJava.add(dir);
                    }
                } else if (MavenMetadataExtractor.NON_JAVA_LANGUAGES.contains(langId)) {
                    if (isMain) {
                        mainOther.add(dir);
                    } else if (isTest) {
                        testOther.add(dir);
                    }
                }
            }

            mainGen.addAll(MavenMetadataExtractor.collectGeneratedDirs(
                    entry.buildDir().resolve("generated-sources"), skipApGen));
            testGen.addAll(MavenMetadataExtractor.collectGeneratedDirs(
                    entry.buildDir().resolve("generated-test-sources"), skipApGen));
            mainOther.addAll(MavenMetadataExtractor.collectSiblingNonJavaDirs(entry.baseDir(), "main"));
            testOther.addAll(MavenMetadataExtractor.collectSiblingNonJavaDirs(entry.baseDir(), "test"));

            var hasMain = MavenMetadataExtractor.hasAnySources(mainJava, mainGen, mainOther);
            var hasTest = MavenMetadataExtractor.hasAnySources(testJava, testGen, testOther);
            var capturedMrDirs = new TreeSet<Path>();
            for (var dirs : mrMainDirs.values()) {
                capturedMrDirs.addAll(dirs);
            }
            var activeOverlays = MavenMetadataExtractor.resolveActiveOverlays(
                    entry.baseDir(), MavenMetadataExtractor.extractMainCompileOverlays(plugins, props), capturedMrDirs);
            var hasOverlays = !activeOverlays.isEmpty();

            var emittedMain = hasMain || !mrMainDirs.isEmpty();
            if (!emittedMain && !mainResources.isEmpty()) {
                units.add(MavenMetadataExtractor.buildResourceOnlyMainUnit(mainResources, compiler.encoding()));
            }
            if (emittedMain || hasOverlays) {
                var mainDeps = resolveUnitDeps(
                        session,
                        projectManager,
                        entry,
                        entriesByGa,
                        PathScope.MAIN_COMPILE,
                        compiler.mainApPaths(),
                        compiler.proc(),
                        apCache,
                        projectDeps);
                if (emittedMain) {
                    units.add(MavenMetadataExtractor.buildMainUnit(
                            entry.buildDir(), mainJava, mainGen, mainOther, mainResources, mainDeps, compiler));
                }

                var combinedOverlays = new ArrayList<ResolvedOverlay>(mrMainDirs.size() + activeOverlays.size());
                for (var mrEntry : mrMainDirs.entrySet()) {
                    if (!MavenMetadataExtractor.containsAnySourceFile(mrEntry.getValue())) {
                        continue;
                    }
                    var release = mrEntry.getKey();
                    combinedOverlays.add(new ResolvedOverlay(
                            new CompileOverlay("java" + release, List.of(), release, null, null, compiler.mainArgs()),
                            List.copyOf(mrEntry.getValue())));
                }
                combinedOverlays.addAll(activeOverlays);

                var usedSourceSets = new TreeSet<>(Set.of("main", "test"));
                units.addAll(MavenMetadataExtractor.buildOverlayUnits(
                        entry.projectPath(),
                        emittedMain,
                        combinedOverlays,
                        usedSourceSets,
                        mainDeps,
                        compiler.encoding()));
            }

            if (hasTest) {
                var testDeps = resolveUnitDeps(
                        session,
                        projectManager,
                        entry,
                        entriesByGa,
                        PathScope.TEST_COMPILE,
                        compiler.testApPaths(),
                        compiler.proc(),
                        apCache,
                        projectDeps);
                units.add(MavenMetadataExtractor.buildTestUnit(
                        entry.projectPath(),
                        entry.buildDir(),
                        emittedMain,
                        testJava,
                        testGen,
                        testOther,
                        testResources,
                        testDeps,
                        compiler,
                        TestSelectionReader.read(rootDir, entry.baseDir(), plugins)));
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

    private static List<String> exposedProjects(Project project, Map<String, ReactorEntry> entriesByGa) {
        var exposed = new TreeSet<String>();
        for (var dep : project.getDependencies()) {
            var sibling = entriesByGa.get(dep.getGroupId() + ":" + dep.getArtifactId());
            if (sibling != null
                    && MavenMetadataExtractor.isExposingScope(dep.getScope().id())
                    && !dep.getType().id().equals(Type.TEST_JAR)
                    && !Objects.equals(dep.getClassifier(), "tests")) {
                exposed.add(sibling.projectPath());
            }
        }
        return List.copyOf(exposed);
    }

    private static ResolvedUnitDeps resolveUnitDeps(
            Session session,
            ProjectManager projectManager,
            ReactorEntry entry,
            Map<String, ReactorEntry> entriesByGa,
            PathScope pathScope,
            List<Coord> explicitApCoords,
            @Nullable String procMode,
            Map<Path, Boolean> apCache,
            Set<String> outProjectDeps) {
        var proj = entry.project();
        var rootNode = session.collectDependencies(proj, pathScope);
        var nodes = session.flattenDependencies(rootNode, pathScope);

        // The order of Maven decides which processor runs first and which of two classes with the same name counts.
        var cp = new LinkedHashSet<Path>();
        var ap = new LinkedHashSet<Path>();
        var reactorDeps = new TreeSet<String>();
        var variantKeys = new TreeMap<String, ProjectVariant>();
        var externalArtifacts = new TreeSet<String>();
        var externalItems = new ArrayList<ExternalDepItem>();
        var coordsToResolve = new ArrayList<ArtifactCoordinates>();
        var seenCoords = new TreeSet<String>();

        for (var node : nodes) {
            var dep = node.getDependency();
            if (dep == null) {
                continue;
            }
            var ga = dep.getGroupId() + ":" + dep.getArtifactId();
            var sibling = entriesByGa.get(ga);
            if (sibling != null) {
                var isTestJar =
                        dep.getType().id().equals(Type.TEST_JAR) || Objects.equals(dep.getClassifier(), "tests");
                MavenMetadataExtractor.recordSiblingReactorDep(
                        entry.projectPath(),
                        sibling.projectPath(),
                        dep.getGroupId() + ":" + dep.getArtifactId() + ":" + dep.getVersion(),
                        isTestJar,
                        outProjectDeps,
                        reactorDeps,
                        variantKeys,
                        externalArtifacts);
                continue;
            }

            externalArtifacts.add(dep.getGroupId() + ":" + dep.getArtifactId() + ":" + dep.getVersion());
            var pathTypes = dep.getType().getPathTypes();
            var isProcessor = pathTypes.contains(JavaPathType.PROCESSOR_CLASSES)
                    || pathTypes.contains(JavaPathType.PROCESSOR_MODULES);
            var isCompile = pathTypes.contains(JavaPathType.CLASSES)
                    || pathTypes.contains(JavaPathType.MODULES)
                    || (isProcessor && dep.getGroupId().equals("org.projectlombok"));
            if (!isCompile && !isProcessor) {
                continue;
            }
            externalItems.add(new ExternalDepItem(dep, isCompile, isProcessor));
            var key = dep.key();
            if (seenCoords.add(key)) {
                coordsToResolve.add(dep.toCoordinates());
            }
        }

        var remoteRepos = projectManager.getRemoteProjectRepositories(proj);
        var resolvedPaths = new TreeMap<String, Path>();
        if (!coordsToResolve.isEmpty()) {
            var downloaded = session.resolveArtifacts(coordsToResolve, remoteRepos);
            for (var art : downloaded) {
                resolvedPaths.put(art.key(), art.getPath().toAbsolutePath().normalize());
            }
        }

        for (var item : externalItems) {
            var path = resolvedPaths.get(item.dep().key());
            if (path == null || !Files.isRegularFile(path)) {
                continue;
            }
            if (item.compile()) {
                cp.add(path);
            }
            if (item.processor() && !"none".equalsIgnoreCase(procMode)) {
                ap.add(path);
            }
        }

        if (!"none".equalsIgnoreCase(procMode)) {
            if (!explicitApCoords.isEmpty()) {
                var apReqCoords = new ArrayList<ArtifactCoordinates>();
                var seenAp = new LinkedHashSet<String>();
                for (var apCoord : explicitApCoords) {
                    externalArtifacts.add(apCoord.gav());
                    var artCoords = session.createArtifactCoordinates(
                            apCoord.groupId(),
                            apCoord.artifactId(),
                            apCoord.version(),
                            apCoord.classifier(),
                            apCoord.type(),
                            null);
                    var depCoords = session.createDependencyCoordinates(artCoords);
                    var apRoot = session.collectDependencies(depCoords, PathScope.MAIN_RUNTIME);
                    for (var node : session.flattenDependencies(apRoot, PathScope.MAIN_RUNTIME)) {
                        var dep = node.getDependency();
                        if (dep != null && seenAp.add(dep.key())) {
                            apReqCoords.add(dep.toCoordinates());
                        }
                    }
                }
                if (!apReqCoords.isEmpty()) {
                    var processors = new TreeMap<String, Path>();
                    for (var art : session.resolveArtifacts(apReqCoords, remoteRepos)) {
                        processors.put(art.key(), art.getPath().toAbsolutePath().normalize());
                    }
                    seenAp.stream()
                            .map(processors::get)
                            .filter(path -> path != null && Files.isRegularFile(path))
                            .forEach(ap::add);
                }
            } else if (ap.isEmpty()) {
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

    private static Map<String, PluginData> extractPlugins(Project project) {
        var map = new TreeMap<String, PluginData>();
        for (var plugin : project.getBuild().getPlugins()) {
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
                    exec.getId(), List.copyOf(exec.getGoals()), toXmlElement(exec.getConfiguration())));
        }
        return new PluginData(topCfg, List.copyOf(execs));
    }

    private static @Nullable XmlElement toXmlElement(@Nullable XmlNode node) {
        if (node == null) {
            return null;
        }
        var children = new ArrayList<XmlElement>();
        for (var c : node.children()) {
            var converted = toXmlElement(c);
            if (converted != null) {
                children.add(converted);
            }
        }
        return new XmlElement(node.name(), node.value(), List.copyOf(children));
    }

    private static Map<String, String> extractProperties(Session session, Project project) {
        return new TreeMap<>(session.getEffectiveProperties(project));
    }

    private static Map<String, String> extractManagedVersions(Project project) {
        var versions = new TreeMap<String, String>();
        for (var d : project.getManagedDependencies()) {
            var ver = d.getVersionConstraint().toString();
            if (!ver.isBlank()) {
                versions.put(d.getGroupId() + ":" + d.getArtifactId(), ver);
            }
        }
        for (var d : project.getDependencies()) {
            var ver = d.getVersionConstraint().toString();
            if (!ver.isBlank()) {
                versions.put(d.getGroupId() + ":" + d.getArtifactId(), ver);
            }
        }
        return versions;
    }
}
