package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.MavenModelParser.Coord;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.io.StringReader;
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
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * XXE-safe DOM parser for Maven 3.x and Maven 4.x {@code help:effective-pom} XML output.
 */
@UtilityClass
final class MavenEffectivePomParser {
    private static final Set<String> NON_JAVA_LANGUAGES = Set.of("kotlin", "groovy", "scala");

    private static final Set<String> PUBLISHING_PLUGINS = Set.of(
            "org.sonatype.central:central-publishing-maven-plugin",
            "org.sonatype.plugins:nexus-staging-maven-plugin",
            "org.apache.maven.plugins:maven-gpg-plugin",
            "org.apache.maven.plugins:maven-plugin-plugin",
            "org.apache.felix:maven-bundle-plugin",
            "biz.aQute.bnd:bnd-maven-plugin");

    record CompilerConfig(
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

    record SourceRoot(
            String scope, String lang, Path dir, @Nullable Integer targetVersion) {}

    record RawModule(
            String ga,
            String gav,
            String artifactId,
            String projectPath,
            String packaging,
            Path baseDir,
            Path buildDir,
            @Nullable String finalName,
            boolean isLibrary,
            List<String> mainClasses,
            List<SourceRoot> sourceRoots,
            List<Path> mainResourceDirs,
            List<Path> testResourceDirs,
            Map<String, Path> systemPaths,
            CompilerConfig compiler) {}

    static List<RawModule> parseEffectivePom(Path canonicalRoot, String xml) {
        var root = parseXml(xml, "effective-pom.xml");
        var projectElements = new ArrayList<Element>();
        if (root.getTagName().equals("projects")) {
            projectElements.addAll(childElements(root, "project"));
        } else if (root.getTagName().equals("project")) {
            projectElements.add(root);
        } else {
            throw new ToolError("unexpected root element <" + root.getTagName() + "> in effective-pom.xml");
        }
        if (projectElements.isEmpty()) {
            throw new ToolError("Maven effective-pom.xml contained no <project> elements");
        }
        var result = new ArrayList<RawModule>(projectElements.size());
        for (var proj : projectElements) {
            result.add(parseProjectElement(canonicalRoot, proj));
        }
        return List.copyOf(result);
    }

    static Element parseXml(String xml, String label) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setNamespaceAware(false);
            var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            var root = doc.getDocumentElement();
            if (root == null) {
                throw new ToolError("empty XML document in " + label);
            }
            return root;
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new ToolError("invalid XML in " + label + ": " + e.getMessage(), e);
        }
    }

    static @Nullable Element firstChild(Element parent, String tag) {
        for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                return e;
            }
        }
        return null;
    }

    static @Nullable String childText(Element parent, String tag) {
        var child = firstChild(parent, tag);
        if (child == null) {
            return null;
        }
        var text = child.getTextContent();
        if (text == null) {
            return null;
        }
        var trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static RawModule parseProjectElement(Path canonicalRoot, Element proj) {
        var parentEl = firstChild(proj, "parent");
        var groupId = childText(proj, "groupId");
        if (groupId == null && parentEl != null) {
            groupId = childText(parentEl, "groupId");
        }
        var artifactId = childText(proj, "artifactId");
        var version = childText(proj, "version");
        if (version == null && parentEl != null) {
            version = childText(parentEl, "version");
        }
        if (groupId == null || artifactId == null) {
            throw new ToolError("Maven effective POM <project> missing groupId or artifactId");
        }
        if (version == null) {
            version = "0";
        }
        var packaging = childTextOr(proj, "packaging", "jar");
        var buildEl = firstChild(proj, "build");
        var baseDir = inferBaseDir(canonicalRoot, buildEl);
        var buildDir = resolveBuildDir(baseDir, buildEl);
        var finalName = buildEl != null ? childText(buildEl, "finalName") : null;
        var projectPath = toProjectPath(canonicalRoot, baseDir, artifactId);

        var props = parseProperties(firstChild(proj, "properties"));
        var managedVersions = parseManagedVersions(proj);
        var systemPaths = parseSystemPaths(proj, baseDir);
        var plugins = collectPlugins(buildEl);

        var compiler = parseCompilerConfig(plugins, props, managedVersions);
        var sourceRoots = parseSourceRoots(baseDir, buildDir, buildEl, plugins, compiler);
        var mainResources = parseResourceDirs(baseDir, buildEl, "resources", "resource", sourceRoots, "main");
        var testResources = parseResourceDirs(baseDir, buildEl, "testResources", "testResource", sourceRoots, "test");

        var mainClasses = extractMainClasses(plugins, props);
        var isLibrary = detectIsLibrary(proj, packaging, plugins, mainClasses);

        return new RawModule(
                groupId + ":" + artifactId,
                groupId + ":" + artifactId + ":" + version,
                artifactId,
                projectPath,
                packaging,
                baseDir,
                buildDir,
                finalName,
                isLibrary,
                mainClasses,
                sourceRoots,
                mainResources,
                testResources,
                systemPaths,
                compiler);
    }

    private static Path inferBaseDir(Path canonicalRoot, @Nullable Element buildEl) {
        if (buildEl != null) {
            var dirText = childText(buildEl, "directory");
            if (dirText != null && !dirText.isBlank()) {
                var parent = Path.of(dirText).toAbsolutePath().normalize().getParent();
                if (parent != null) {
                    return GradleModelCache.canonicalize(parent);
                }
            }
            var srcText = childText(buildEl, "sourceDirectory");
            if (srcText != null && !srcText.isBlank()) {
                var normalized =
                        Path.of(srcText).toAbsolutePath().normalize().toString().replace('\\', '/');
                var idx = normalized.lastIndexOf("/src/");
                if (idx > 0) {
                    return GradleModelCache.canonicalize(Path.of(normalized.substring(0, idx)));
                }
            }
        }
        return canonicalRoot;
    }

    private static Path resolveBuildDir(Path baseDir, @Nullable Element buildEl) {
        if (buildEl != null) {
            var dirText = childText(buildEl, "directory");
            if (dirText != null && !dirText.isBlank()) {
                return resolveAgainst(baseDir, dirText);
            }
        }
        return baseDir.resolve("target");
    }

    private static String toProjectPath(Path canonicalRoot, Path baseDir, String artifactId) {
        if (baseDir.equals(canonicalRoot)) {
            return ":";
        }
        if (baseDir.startsWith(canonicalRoot)) {
            var rel = canonicalRoot.relativize(baseDir).toString().replace('\\', '/');
            return ":" + rel.replace('/', ':');
        }
        return ":" + artifactId;
    }

    private static Map<String, String> parseProperties(@Nullable Element propsEl) {
        var props = new TreeMap<String, String>();
        if (propsEl == null) {
            return props;
        }
        for (var n = propsEl.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTextContent() != null) {
                props.put(e.getTagName(), e.getTextContent().trim());
            }
        }
        return props;
    }

    private static Map<String, String> parseManagedVersions(Element proj) {
        var versions = new TreeMap<String, String>();
        var dm = firstChild(proj, "dependencyManagement");
        if (dm != null) {
            collectDependencyVersions(firstChild(dm, "dependencies"), versions);
        }
        collectDependencyVersions(firstChild(proj, "dependencies"), versions);
        return versions;
    }

    private static void collectDependencyVersions(@Nullable Element depsEl, Map<String, String> out) {
        if (depsEl == null) {
            return;
        }
        for (var dep : childElements(depsEl, "dependency")) {
            var g = childText(dep, "groupId");
            var a = childText(dep, "artifactId");
            var v = childText(dep, "version");
            if (g != null && a != null && v != null && !v.isBlank()) {
                out.put(g + ":" + a, v);
            }
        }
    }

    private static Map<String, Path> parseSystemPaths(Element proj, Path baseDir) {
        var result = new TreeMap<String, Path>();
        var depsEl = firstChild(proj, "dependencies");
        if (depsEl == null) {
            return result;
        }
        for (var dep : childElements(depsEl, "dependency")) {
            var scope = childText(dep, "scope");
            var sysPath = childText(dep, "systemPath");
            var g = childText(dep, "groupId");
            var a = childText(dep, "artifactId");
            if (Objects.equals(scope, "system") && sysPath != null && g != null && a != null) {
                result.put(g + ":" + a, resolveAgainst(baseDir, sysPath));
            }
        }
        return result;
    }

    private static Map<String, Element> collectPlugins(@Nullable Element buildEl) {
        var plugins = new TreeMap<String, Element>();
        var pluginsEl = buildEl != null ? firstChild(buildEl, "plugins") : null;
        if (pluginsEl == null) {
            return plugins;
        }
        for (var p : childElements(pluginsEl, "plugin")) {
            var g = childTextOr(p, "groupId", "org.apache.maven.plugins");
            var a = childText(p, "artifactId");
            if (a != null) {
                plugins.put(g + ":" + a, p);
            }
        }
        return plugins;
    }

    private static CompilerConfig parseCompilerConfig(
            Map<String, Element> plugins, Map<String, String> props, Map<String, String> managedVersions) {
        var plugin = plugins.get("org.apache.maven.plugins:maven-compiler-plugin");
        var topCfg = plugin != null ? firstChild(plugin, "configuration") : null;
        var compileCfg = findExecutionConfig(plugin, "default-compile", "compile");
        var testCompileCfg = findExecutionConfig(plugin, "default-testCompile", "testCompile");

        var release = firstInt(
                cfgText(compileCfg, "release"), cfgText(topCfg, "release"), props.get("maven.compiler.release"));
        var source = firstNonBlank(
                cfgText(compileCfg, "source"), cfgText(topCfg, "source"), props.get("maven.compiler.source"));
        var target = firstNonBlank(
                cfgText(compileCfg, "target"), cfgText(topCfg, "target"), props.get("maven.compiler.target"));

        var testRelease = firstInt(
                cfgText(testCompileCfg, "release"),
                cfgText(topCfg, "testRelease"),
                props.get("maven.compiler.testRelease"));
        if (testRelease == null) {
            testRelease = release;
        }
        var testSource = firstNonBlank(
                cfgText(testCompileCfg, "source"),
                cfgText(topCfg, "testSource"),
                props.get("maven.compiler.testSource"),
                source);
        var testTarget = firstNonBlank(
                cfgText(testCompileCfg, "target"),
                cfgText(topCfg, "testTarget"),
                props.get("maven.compiler.testTarget"),
                target);

        var encoding = firstNonBlank(
                cfgText(compileCfg, "encoding"),
                cfgText(topCfg, "encoding"),
                props.get("project.build.sourceEncoding"),
                "UTF-8");
        var proc =
                firstNonBlank(cfgText(compileCfg, "proc"), cfgText(topCfg, "proc"), props.get("maven.compiler.proc"));

        var mainArgs = extractCompilerArgs(topCfg, compileCfg, props, false);
        var testArgs = extractCompilerArgs(topCfg, testCompileCfg, props, true);

        var topAps = extractAnnotationProcessorPaths(topCfg, managedVersions);
        var mainAps = extractAnnotationProcessorPaths(compileCfg, managedVersions);
        var testAps = extractAnnotationProcessorPaths(testCompileCfg, managedVersions);
        var effectiveMainAps = mainAps.isEmpty() ? topAps : mainAps;
        var effectiveTestAps = testAps.isEmpty() ? effectiveMainAps : testAps;

        return new CompilerConfig(
                release,
                source,
                target,
                testRelease,
                testSource,
                testTarget,
                encoding != null ? encoding : "UTF-8",
                proc,
                mainArgs,
                testArgs,
                effectiveMainAps,
                effectiveTestAps);
    }

    private static List<String> extractCompilerArgs(
            @Nullable Element topCfg, @Nullable Element execCfg, Map<String, String> props, boolean isTest) {
        var raw = new ArrayList<String>();
        var paramsFlag = firstNonBlank(
                cfgText(execCfg, "parameters"), cfgText(topCfg, "parameters"), props.get("maven.compiler.parameters"));
        if ("true".equalsIgnoreCase(paramsFlag)) {
            raw.add("-parameters");
        }
        var previewFlag = firstNonBlank(
                cfgText(execCfg, "enablePreview"),
                cfgText(topCfg, "enablePreview"),
                props.get("maven.compiler.enablePreview"));
        if ("true".equalsIgnoreCase(previewFlag)) {
            raw.add("--enable-preview");
        }
        collectArgsFromElement(topCfg, isTest ? "testCompilerArgs" : "compilerArgs", raw);
        if (isTest) {
            collectArgsFromElement(topCfg, "compilerArgs", raw);
        }
        collectArgsFromElement(execCfg, "compilerArgs", raw);
        return filterSafeCompilerArgs(raw);
    }

    private static void collectArgsFromElement(@Nullable Element cfg, String tag, List<String> out) {
        var container = cfg != null ? firstChild(cfg, tag) : null;
        if (container == null) {
            return;
        }
        for (var n = container.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e
                    && e.getTextContent() != null
                    && !e.getTextContent().isBlank()) {
                out.add(e.getTextContent().trim());
            }
        }
    }

    private static List<String> filterSafeCompilerArgs(List<String> rawArgs) {
        var filtered = new ArrayList<String>();
        for (var i = 0; i < rawArgs.size(); i++) {
            var a = rawArgs.get(i);
            if (isSafeCompilerArg(a)) {
                filtered.add(a);
                if (takesNextArgValue(a) && i + 1 < rawArgs.size()) {
                    filtered.add(rawArgs.get(++i));
                }
            }
        }
        return List.copyOf(filtered);
    }

    private static boolean isSafeCompilerArg(String arg) {
        return arg.equals("--enable-preview")
                || arg.equals("-parameters")
                || arg.startsWith("-A")
                || arg.startsWith("--add-exports")
                || arg.startsWith("--add-opens")
                || arg.startsWith("--add-reads")
                || arg.startsWith("--add-modules")
                || arg.startsWith("--patch-module");
    }

    private static boolean takesNextArgValue(String arg) {
        return arg.equals("--add-exports")
                || arg.equals("--add-opens")
                || arg.equals("--add-reads")
                || arg.equals("--add-modules")
                || arg.equals("--patch-module");
    }

    private static List<Coord> extractAnnotationProcessorPaths(
            @Nullable Element cfg, Map<String, String> managedVersions) {
        var container = cfg != null ? firstChild(cfg, "annotationProcessorPaths") : null;
        if (container == null) {
            return List.of();
        }
        var coords = new ArrayList<Coord>();
        for (var n = container.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) {
                continue;
            }
            var g = childText(e, "groupId");
            var a = childText(e, "artifactId");
            if (g == null || a == null) {
                continue;
            }
            var v = childText(e, "version");
            if (v == null || v.isBlank()) {
                v = managedVersions.get(g + ":" + a);
            }
            if (v == null || v.isBlank()) {
                continue;
            }
            coords.add(new Coord(g, a, childTextOr(e, "type", "jar"), childText(e, "classifier"), v));
        }
        return List.copyOf(coords);
    }

    private static List<SourceRoot> parseSourceRoots(
            Path baseDir,
            Path buildDir,
            @Nullable Element buildEl,
            Map<String, Element> plugins,
            CompilerConfig compiler) {
        var roots = new ArrayList<SourceRoot>();
        var mainSrcText = buildEl != null ? childText(buildEl, "sourceDirectory") : null;
        var testSrcText = buildEl != null ? childText(buildEl, "testSourceDirectory") : null;
        var defaultMainJava =
                mainSrcText != null ? resolveAgainst(baseDir, mainSrcText) : baseDir.resolve("src/main/java");
        var defaultTestJava =
                testSrcText != null ? resolveAgainst(baseDir, testSrcText) : baseDir.resolve("src/test/java");

        // Maven 4 <build><sources><source> elements (modelVersion 4.1.0).
        var sourcesEl = buildEl != null ? firstChild(buildEl, "sources") : null;
        var hasMainJavaFromSources = false;
        var hasTestJavaFromSources = false;
        if (sourcesEl != null) {
            for (var src : childElements(sourcesEl, "source")) {
                var scope = childTextOr(src, "scope", "main").toLowerCase(Locale.ROOT);
                var lang = childTextOr(src, "lang", "java").toLowerCase(Locale.ROOT);
                var dirText = childText(src, "directory");
                var targetVer = parseInteger(childText(src, "targetVersion"));
                var dir = resolveMaven4SourceDir(baseDir, scope, lang, dirText, defaultMainJava, defaultTestJava);
                if (lang.equals("java") && targetVer == null) {
                    if (scope.equals("main")) {
                        hasMainJavaFromSources = true;
                    } else if (scope.equals("test")) {
                        hasTestJavaFromSources = true;
                    }
                }
                roots.add(new SourceRoot(scope, lang, dir, targetVer));
            }
        }
        if (!hasMainJavaFromSources) {
            roots.add(new SourceRoot("main", "java", defaultMainJava, null));
        }
        if (!hasTestJavaFromSources) {
            roots.add(new SourceRoot("test", "java", defaultTestJava, null));
        }

        var buildHelper = plugins.get("org.codehaus.mojo:build-helper-maven-plugin");
        if (buildHelper != null) {
            collectBuildHelperDirs(buildHelper, "add-source", "main", baseDir, roots);
            collectBuildHelperDirs(buildHelper, "add-test-source", "test", baseDir, roots);
        }

        for (var lang : NON_JAVA_LANGUAGES) {
            var mainDir = baseDir.resolve("src/main/" + lang);
            if (Files.isDirectory(mainDir)) {
                roots.add(new SourceRoot("main", lang, mainDir, null));
            }
            var testDir = baseDir.resolve("src/test/" + lang);
            if (Files.isDirectory(testDir)) {
                roots.add(new SourceRoot("test", lang, testDir, null));
            }
        }

        var skipApGeneratedDirs = !"none".equalsIgnoreCase(compiler.proc());
        collectGeneratedDirs(buildDir.resolve("generated-sources"), "main", skipApGeneratedDirs, roots);
        collectGeneratedDirs(buildDir.resolve("generated-test-sources"), "test", skipApGeneratedDirs, roots);
        return List.copyOf(roots);
    }

    private static Path resolveMaven4SourceDir(
            Path baseDir,
            String scope,
            String lang,
            @Nullable String dirText,
            Path defaultMainJava,
            Path defaultTestJava) {
        if (dirText != null && !dirText.isBlank()) {
            return resolveAgainst(baseDir, dirText);
        }
        if (lang.equals("resources")) {
            return baseDir.resolve("src").resolve(scope).resolve("resources");
        }
        if (lang.equals("java") && scope.equals("main")) {
            return defaultMainJava;
        }
        if (lang.equals("java") && scope.equals("test")) {
            return defaultTestJava;
        }
        return baseDir.resolve("src").resolve(scope).resolve(lang);
    }

    private static void collectBuildHelperDirs(
            Element plugin, String goal, String scope, Path baseDir, List<SourceRoot> out) {
        var executions = firstChild(plugin, "executions");
        if (executions == null) {
            return;
        }
        for (var exec : childElements(executions, "execution")) {
            if (!executionHasGoal(exec, goal)) {
                continue;
            }
            var cfg = firstChild(exec, "configuration");
            var sources = cfg != null ? firstChild(cfg, "sources") : null;
            if (sources == null) {
                continue;
            }
            for (var s : childElements(sources, "source")) {
                var txt = s.getTextContent();
                if (txt != null && !txt.isBlank()) {
                    out.add(new SourceRoot(scope, "java", resolveAgainst(baseDir, txt.trim()), null));
                }
            }
        }
    }

    private static void collectGeneratedDirs(
            Path generatedBase, String scope, boolean skipApGeneratedDirs, List<SourceRoot> out) {
        if (!Files.isDirectory(generatedBase)) {
            return;
        }
        try (var stream = Files.list(generatedBase)) {
            for (var dir : stream.filter(Files::isDirectory).sorted().toList()) {
                var name = dir.getFileName().toString();
                if (skipApGeneratedDirs && (name.equals("annotations") || name.equals("test-annotations"))) {
                    continue;
                }
                out.add(new SourceRoot(scope, "generated-java", dir, null));
            }
        } catch (IOException ignored) {
            // Best-effort generated directory scan.
        }
    }

    private static List<Path> parseResourceDirs(
            Path baseDir,
            @Nullable Element buildEl,
            String containerTag,
            String itemTag,
            List<SourceRoot> sourceRoots,
            String scope) {
        var dirs = new TreeSet<Path>();
        var container = buildEl != null ? firstChild(buildEl, containerTag) : null;
        if (container != null) {
            for (var r : childElements(container, itemTag)) {
                var d = childText(r, "directory");
                if (d != null && !d.isBlank()) {
                    var resolved = resolveAgainst(baseDir, d);
                    if (Files.isDirectory(resolved)) {
                        dirs.add(resolved);
                    }
                }
            }
        }
        for (var sr : sourceRoots) {
            if (sr.scope().equals(scope) && sr.lang().equals("resources") && Files.isDirectory(sr.dir())) {
                dirs.add(sr.dir());
            }
        }
        return List.copyOf(dirs);
    }

    private static List<String> extractMainClasses(Map<String, Element> plugins, Map<String, String> props) {
        var mainClasses = new TreeSet<String>();
        addIfNonBlank(mainClasses, props.get("start-class"));
        addIfNonBlank(mainClasses, props.get("exec.mainClass"));
        for (var coord : List.of(
                "org.springframework.boot:spring-boot-maven-plugin",
                "org.codehaus.mojo:exec-maven-plugin",
                "org.apache.maven.plugins:maven-shade-plugin")) {
            var p = plugins.get(coord);
            if (p != null) {
                addPluginConfigMainClass(p, mainClasses);
            }
        }
        for (var coord : List.of(
                "org.apache.maven.plugins:maven-jar-plugin", "org.apache.maven.plugins:maven-assembly-plugin")) {
            var p = plugins.get(coord);
            if (p != null) {
                addArchiveMainClass(p, mainClasses);
            }
        }
        return List.copyOf(mainClasses);
    }

    private static void addPluginConfigMainClass(Element plugin, Set<String> out) {
        addIfNonBlank(out, cfgText(firstChild(plugin, "configuration"), "mainClass"));
        var execs = firstChild(plugin, "executions");
        if (execs == null) {
            return;
        }
        for (var e : childElements(execs, "execution")) {
            var cfg = firstChild(e, "configuration");
            addIfNonBlank(out, cfgText(cfg, "mainClass"));
            var transformers = cfg != null ? firstChild(cfg, "transformers") : null;
            if (transformers != null) {
                for (var t : childElements(transformers, "transformer")) {
                    addIfNonBlank(out, cfgText(t, "mainClass"));
                }
            }
        }
    }

    private static void addArchiveMainClass(Element plugin, Set<String> out) {
        var cfg = firstChild(plugin, "configuration");
        var archive = cfg != null ? firstChild(cfg, "archive") : null;
        if (archive == null) {
            return;
        }
        addIfNonBlank(out, cfgText(firstChild(archive, "manifest"), "mainClass"));
        addIfNonBlank(out, cfgText(firstChild(archive, "manifestEntries"), "Main-Class"));
    }

    private static boolean detectIsLibrary(
            Element proj, String packaging, Map<String, Element> plugins, List<String> mainClasses) {
        if (packaging.equals("war") || packaging.equals("ear") || packaging.equals("pom")) {
            return false;
        }
        if (isExecutableSpringBoot(plugins)
                || plugins.containsKey("io.quarkus:quarkus-maven-plugin")
                || plugins.containsKey("io.quarkus.platform:quarkus-maven-plugin")
                || plugins.containsKey("io.micronaut.maven:micronaut-maven-plugin")
                || !mainClasses.isEmpty()) {
            return false;
        }
        var deployPlugin = plugins.get("org.apache.maven.plugins:maven-deploy-plugin");
        if (deployPlugin != null
                && "true".equalsIgnoreCase(cfgText(firstChild(deployPlugin, "configuration"), "skip"))) {
            return false;
        }
        if (packaging.equals("maven-plugin") || packaging.equals("bundle")) {
            return true;
        }
        for (var pub : PUBLISHING_PLUGINS) {
            if (plugins.containsKey(pub)) {
                return true;
            }
        }
        var dist = firstChild(proj, "distributionManagement");
        return dist != null
                && (firstChild(dist, "repository") != null || firstChild(dist, "snapshotRepository") != null);
    }

    private static boolean isExecutableSpringBoot(Map<String, Element> plugins) {
        var boot = plugins.get("org.springframework.boot:spring-boot-maven-plugin");
        if (boot == null) {
            return false;
        }
        if ("true".equalsIgnoreCase(cfgText(firstChild(boot, "configuration"), "skip"))) {
            return false;
        }
        var execs = firstChild(boot, "executions");
        if (execs == null) {
            return true;
        }
        var sawRepackage = false;
        for (var e : childElements(execs, "execution")) {
            if (executionHasGoal(e, "repackage")) {
                sawRepackage = true;
                if (!"true".equalsIgnoreCase(cfgText(firstChild(e, "configuration"), "skip"))) {
                    return true;
                }
            }
        }
        return !sawRepackage;
    }

    private static @Nullable Element findExecutionConfig(@Nullable Element plugin, String execId, String goal) {
        var execs = plugin != null ? firstChild(plugin, "executions") : null;
        if (execs == null) {
            return null;
        }
        for (var e : childElements(execs, "execution")) {
            if (execId.equals(childText(e, "id")) || executionHasGoal(e, goal)) {
                var cfg = firstChild(e, "configuration");
                if (cfg != null) {
                    return cfg;
                }
            }
        }
        return null;
    }

    private static boolean executionHasGoal(Element exec, String goal) {
        var goals = firstChild(exec, "goals");
        if (goals == null) {
            return false;
        }
        for (var g : childElements(goals, "goal")) {
            if (goal.equals(g.getTextContent().trim())) {
                return true;
            }
        }
        return false;
    }

    private static List<Element> childElements(Element parent, String tag) {
        var list = new ArrayList<Element>();
        for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                list.add(e);
            }
        }
        return list;
    }

    private static String childTextOr(Element parent, String tag, String fallback) {
        var val = childText(parent, tag);
        return val != null ? val : fallback;
    }

    private static @Nullable String cfgText(@Nullable Element cfg, String tag) {
        return cfg != null ? childText(cfg, tag) : null;
    }

    private static Path resolveAgainst(Path baseDir, String raw) {
        var p = Path.of(raw);
        return (p.isAbsolute() ? p : baseDir.resolve(p)).toAbsolutePath().normalize();
    }

    private static @Nullable String firstNonBlank(@Nullable String... values) {
        for (var v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static @Nullable Integer firstInt(@Nullable String... values) {
        for (var v : values) {
            var parsed = parseInteger(v);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private static @Nullable Integer parseInteger(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        var trimmed = raw.trim();
        if (trimmed.startsWith("1.")) {
            trimmed = trimmed.substring(2);
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void addIfNonBlank(Set<String> target, @Nullable String value) {
        if (value != null && !value.isBlank() && !value.contains("${")) {
            target.add(value.trim());
        }
    }
}
