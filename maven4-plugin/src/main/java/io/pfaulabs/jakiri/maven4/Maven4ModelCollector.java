package io.pfaulabs.jakiri.maven4;

import io.pfaulabs.jakiri.maven.MavenMetadataExtractor;
import io.pfaulabs.jakiri.maven.MavenPluginModels.Coord;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ExecutionData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

/**
 * Collects a normalized whole-reactor model directly from Maven 4's native {@link Session},
 * {@link ProjectManager}, and {@code PathScope}/{@code JavaPathType} APIs, including Maven 4
 * multi-release {@code <sources>} ({@code targetVersion}) and {@code processor} dependency types.
 */
@UtilityClass
final class Maven4ModelCollector {
    record CollectedReactor(Path rootDir, List<ModuleData> modules) {}

    private record ReactorEntry(Project project, String projectPath, Path baseDir, Path buildDir) {}

    private record ExternalDepItem(Dependency dep, boolean compile, boolean processor) {}

    private record ResolvedUnitDeps(
            List<Path> classpath,
            List<Path> apPath,
            List<String> reactorDeps,
            List<ProjectVariant> projectVariants,
            List<String> externalArtifacts) {}

    static CollectedReactor collect(Session session) {
        var projects = session.getProjects();
        if (projects.isEmpty()) {
            throw new MojoException("Maven 4 session contains no projects");
        }
        var rootDir = MavenMetadataExtractor.canonicalize(session.getRootDirectory());
        var projectManager = session.getService(ProjectManager.class);

        var entriesByGa = new TreeMap<String, ReactorEntry>();
        var orderedEntries = new ArrayList<ReactorEntry>(projects.size());
        for (var project : projects) {
            var baseDir = MavenMetadataExtractor.canonicalize(project.getBasedir());
            var buildDir = resolveBuildDir(baseDir, project);
            var projectPath = MavenMetadataExtractor.toProjectPath(rootDir, baseDir, project.getArtifactId());
            var entry = new ReactorEntry(project, projectPath, baseDir, buildDir);
            entriesByGa.put(project.getGroupId() + ":" + project.getArtifactId(), entry);
            orderedEntries.add(entry);
        }

        var apCache = new TreeMap<Path, Boolean>();
        var modules = new ArrayList<ModuleData>(orderedEntries.size());
        for (var entry : orderedEntries) {
            modules.add(buildModule(session, projectManager, entry, entriesByGa, apCache));
        }
        return new CollectedReactor(rootDir, List.copyOf(modules));
    }

    private static ModuleData buildModule(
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
        var isLibrary = MavenMetadataExtractor.detectIsLibrary(packaging, plugins, mainClasses, hasDistRepo);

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
                        var name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                        if (!skipApGen || (!name.equals("annotations") && !name.equals("test-annotations"))) {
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

            var hasMain = MavenMetadataExtractor.containsAnySourceFile(mainJava)
                    || MavenMetadataExtractor.containsAnySourceFile(mainGen)
                    || MavenMetadataExtractor.containsAnySourceFile(mainOther);
            var hasTest = MavenMetadataExtractor.containsAnySourceFile(testJava)
                    || MavenMetadataExtractor.containsAnySourceFile(testGen)
                    || MavenMetadataExtractor.containsAnySourceFile(testOther);

            if (hasMain || !mrMainDirs.isEmpty()) {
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
                var otherClasses = !mainOther.isEmpty()
                                && Files.isDirectory(entry.buildDir().resolve("classes"))
                        ? List.of(entry.buildDir().resolve("classes"))
                        : List.<Path>of();
                units.add(UnitData.builder()
                        .sourceSet("main")
                        .javaDirs(List.copyOf(mainJava))
                        .generatedDirs(List.copyOf(mainGen))
                        .otherSourceDirs(List.copyOf(mainOther))
                        .otherClassesDirs(otherClasses)
                        .resourceDirs(List.copyOf(mainResources))
                        .classpath(mainDeps.classpath())
                        .annotationProcessorPath(mainDeps.apPath())
                        .dependencies(mainDeps.reactorDeps())
                        .projectVariants(mainDeps.projectVariants())
                        .externalArtifacts(mainDeps.externalArtifacts())
                        .release(compiler.release())
                        .sourceCompatibility(compiler.source())
                        .targetCompatibility(compiler.target())
                        .encoding(compiler.encoding())
                        .compilerArgs(compiler.mainArgs())
                        .build());

                for (var mrEntry : mrMainDirs.entrySet()) {
                    if (!MavenMetadataExtractor.containsAnySourceFile(mrEntry.getValue())) {
                        continue;
                    }
                    var mrDeps = new TreeSet<>(mainDeps.reactorDeps());
                    mrDeps.add(entry.projectPath() + "/main");
                    units.add(UnitData.builder()
                            .sourceSet("java" + mrEntry.getKey())
                            .javaDirs(List.copyOf(mrEntry.getValue()))
                            .generatedDirs(List.of())
                            .otherSourceDirs(List.of())
                            .otherClassesDirs(List.of())
                            .resourceDirs(List.of())
                            .classpath(mainDeps.classpath())
                            .annotationProcessorPath(mainDeps.apPath())
                            .dependencies(List.copyOf(mrDeps))
                            .projectVariants(mainDeps.projectVariants())
                            .externalArtifacts(mainDeps.externalArtifacts())
                            .release(mrEntry.getKey())
                            .encoding(compiler.encoding())
                            .compilerArgs(compiler.mainArgs())
                            .build());
                }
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
                var reactorDeps = new TreeSet<>(testDeps.reactorDeps());
                if (hasMain || !mrMainDirs.isEmpty()) {
                    reactorDeps.add(entry.projectPath() + "/main");
                }
                var otherClasses = !testOther.isEmpty()
                                && Files.isDirectory(entry.buildDir().resolve("test-classes"))
                        ? List.of(entry.buildDir().resolve("test-classes"))
                        : List.<Path>of();
                units.add(UnitData.builder()
                        .sourceSet("test")
                        .javaDirs(List.copyOf(testJava))
                        .generatedDirs(List.copyOf(testGen))
                        .otherSourceDirs(List.copyOf(testOther))
                        .otherClassesDirs(otherClasses)
                        .resourceDirs(List.copyOf(testResources))
                        .classpath(testDeps.classpath())
                        .annotationProcessorPath(testDeps.apPath())
                        .dependencies(List.copyOf(reactorDeps))
                        .projectVariants(testDeps.projectVariants())
                        .externalArtifacts(testDeps.externalArtifacts())
                        .release(compiler.testRelease())
                        .sourceCompatibility(compiler.testSource())
                        .targetCompatibility(compiler.testTarget())
                        .encoding(compiler.encoding())
                        .compilerArgs(compiler.testArgs())
                        .build());
            }
        }

        return ModuleData.builder()
                .projectPath(entry.projectPath())
                .artifactId(proj.getArtifactId())
                .buildDir(entry.buildDir())
                .isLibrary(isLibrary)
                .mainClasses(mainClasses)
                .projectDependencies(List.copyOf(projectDeps))
                .artifacts(artifacts)
                .units(List.copyOf(units))
                .build();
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

        var cp = new TreeSet<Path>();
        var ap = new TreeSet<Path>();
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
                if (sibling.projectPath().equals(entry.projectPath())) {
                    continue;
                }
                outProjectDeps.add(sibling.projectPath());
                var isTestJar =
                        dep.getType().id().equals(Type.TEST_JAR) || Objects.equals(dep.getClassifier(), "tests");
                var variant = isTestJar ? "test" : "main";
                reactorDeps.add(sibling.projectPath() + "/" + variant);
                variantKeys.put(
                        sibling.projectPath() + "|" + variant, new ProjectVariant(sibling.projectPath(), variant));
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
                var apReqCoords = new ArrayList<ArtifactCoordinates>(explicitApCoords.size());
                for (var apCoord : explicitApCoords) {
                    externalArtifacts.add(apCoord.gav());
                    apReqCoords.add(session.createArtifactCoordinates(
                            apCoord.groupId(),
                            apCoord.artifactId(),
                            apCoord.version(),
                            apCoord.classifier(),
                            apCoord.type(),
                            null));
                }
                for (var art : session.resolveArtifacts(apReqCoords, remoteRepos)) {
                    ap.add(art.getPath().toAbsolutePath().normalize());
                }
            } else if (ap.isEmpty()) {
                for (var jar : cp) {
                    if (MavenMetadataExtractor.isAnnotationProcessorJar(jar, apCache)) {
                        ap.add(jar);
                    }
                }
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
            map.put(g + ":" + a, toPluginData(g + ":" + a, plugin));
        }
        return map;
    }

    private static PluginData toPluginData(String ga, Plugin plugin) {
        var topCfg = toXmlElement(plugin.getConfiguration());
        var execs = new ArrayList<ExecutionData>();
        for (var exec : plugin.getExecutions()) {
            execs.add(new ExecutionData(
                    exec.getId(), List.copyOf(exec.getGoals()), toXmlElement(exec.getConfiguration())));
        }
        return new PluginData(ga, topCfg, List.copyOf(execs));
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

    private static Path resolveBuildDir(Path baseDir, Project project) {
        var dir = project.getBuild().getDirectory();
        if (dir != null && !dir.isBlank()) {
            return baseDir.resolve(dir).toAbsolutePath().normalize();
        }
        return baseDir.resolve("target");
    }
}
