package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.UnitCache.FileMeta;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import lombok.experimental.UtilityClass;

/**
 * Compiler option assembly, annotation-processor filtering, source collection/overlay helpers,
 * file-manager pooling, JPMS helpers, and stdout redirection shared by {@link JavacBatchRunner}.
 */
@UtilityClass
final class JavacOptions {
    private static final int MAX_REPORTED_ERRORS = 30;
    private static final int HOST_JAVA_FEATURE = Runtime.version().feature();
    private static final String AP_SERVICE_RESOURCE = "META-INF/services/javax.annotation.processing.Processor";

    private static final List<String> METADATA_ONLY_AP_PREFIXES = List.of(
            "io.micronaut.annotation.processing.",
            "org.openjdk.jmh.generators.",
            "org.openjdk.jcstress.infra.processors.",
            "org.junit.platform.configuration.processor.",
            "org.springframework.boot.configurationprocessor.",
            "com.google.auto.service.processor."
    );

    private static final List<String> UNREADABLE_AP_JAR = List.of("<unreadable>");

    private static final Pattern DEFERRED_EXPORT_PAT =
            Pattern.compile("\\b(?:exports|opens)\\s+([a-zA-Z0-9_.]+)");
    private static final Pattern DEFERRED_PROVIDES_PAT =
            Pattern.compile("\\bprovides\\s+([a-zA-Z0-9_.]+)\\s+with\\s+([^;]+);");

    private static final Object STDOUT_LOCK = new Object();
    private static int stdoutRedirectDepth = 0;
    private static PrintStream savedStdout = null;


    record SourceEntry(
            Path path,
            String relPath,
            String content,
            boolean generated,
            JavaFileObject fileObject
    ) {}

    record CompilerOptions(
            List<String> options,
            Integer releaseFlag,
            boolean hasClasspath,
            boolean hasProcessorPath,
            boolean apFiltered,
            boolean canPoolFileManager
    ) {}

    record FmKey(Integer releaseFlag, String encoding) {}

    static final class FmPool implements AutoCloseable {
        private final ConcurrentHashMap<Long, Map<FmKey, StandardJavaFileManager>> perThread =
                new ConcurrentHashMap<>();
        private final List<StandardJavaFileManager> allCreated =
                Collections.synchronizedList(new ArrayList<>());

        StandardJavaFileManager acquire(JavaCompiler compiler, FmKey key, Charset charset) {
            long tid = Thread.currentThread().threadId();
            Map<FmKey, StandardJavaFileManager> threadMap = perThread.computeIfAbsent(tid, k -> new HashMap<>());
            StandardJavaFileManager fm = threadMap.get(key);
            if (fm == null) {
                fm = compiler.getStandardFileManager(null, Locale.ROOT, charset);
                threadMap.put(key, fm);
                allCreated.add(fm);
            }
            return fm;
        }

        @Override
        public void close() {
            synchronized (allCreated) {
                for (StandardJavaFileManager fm : allCreated) {
                    try {
                        fm.close();
                    } catch (IOException ignored) {
                    }
                }
                allCreated.clear();
            }
            perThread.clear();
        }
    }

    static final class RunCaches {
        final ConcurrentHashMap<Path, FileMeta> fileMeta = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Path, List<String>> apServices = new ConcurrentHashMap<>();

        FileMeta stat(Path path) {
            return UnitCache.statCached(path, fileMeta);
        }

        List<String> readApServices(Path jarPath) {
            return apServices.computeIfAbsent(jarPath, JavacOptions::inspectApJar);
        }
    }

    record ClasspathTraits(
            boolean hasReflectiveSerializer,
            boolean hasDaggerOrGuice,
            boolean hasLombok,
            int effectiveLanguageLevel
    ) {}

    private record ApSelection(boolean hasProcessorPath, boolean apFiltered) {}

    static List<SourceEntry> applyOverlayToBaseline(
            Path rootDir,
            UnitModel unit,
            List<SourceEntry> base,
            Map<Path, String> normOverrides,
            Set<Path> normDeleted
    ) {
        if (normOverrides.isEmpty() && normDeleted.isEmpty()) {
            return base;
        }
        var extraEntries = findNewOverlayEntries(unit, base, normOverrides, normDeleted);
        var anyChanged = !extraEntries.isEmpty() || base.stream()
                .anyMatch(se -> normDeleted.contains(se.path()) || normOverrides.containsKey(se.path()));
        if (!anyChanged) {
            return base;
        }

        var result = new ArrayList<SourceEntry>(base.size() + extraEntries.size());
        for (var se : base) {
            if (normDeleted.contains(se.path())) {
                continue;
            }
            if (normOverrides.containsKey(se.path())) {
                var content = normalizeContent(normOverrides.get(se.path()));
                var jfo = InMemoryFileManager.inMemorySource(se.path().toUri(), content);
                result.add(new SourceEntry(se.path(), se.relPath(), content, se.generated(), jfo));
            } else {
                result.add(se);
            }
        }
        if (!extraEntries.isEmpty()) {
            for (var e : extraEntries.entrySet()) {
                var abs = e.getKey();
                var content = normalizeContent(normOverrides.get(abs));
                var rel = relativePath(rootDir, abs);
                var jfo = InMemoryFileManager.inMemorySource(abs.toUri(), content);
                result.add(new SourceEntry(abs, rel, content, e.getValue(), jfo));
            }
            result.sort(Comparator.comparing(SourceEntry::path));
        }
        return result;
    }

    private static Map<Path, Boolean> findNewOverlayEntries(
            UnitModel unit,
            List<SourceEntry> base,
            Map<Path, String> normOverrides,
            Set<Path> normDeleted
    ) {
        var extraEntries = new TreeMap<Path, Boolean>();
        for (var overridePath : normOverrides.keySet()) {
            if (normDeleted.contains(overridePath)
                    || !overridePath.getFileName().toString().endsWith(".java")
                    || containsPath(base, overridePath)) {
                continue;
            }
            var gen = belongsToUnitDirs(unit, overridePath);
            if (gen != null) {
                extraEntries.put(overridePath, gen);
            }
        }
        return extraEntries;
    }

    private static boolean containsPath(List<SourceEntry> entries, Path target) {
        for (var se : entries) {
            if (se.path().equals(target)) {
                return true;
            }
        }
        return false;
    }

    private static Boolean belongsToUnitDirs(UnitModel unit, Path abs) {
        for (Path d : unit.javaDirs()) {
            if (abs.startsWith(d.toAbsolutePath().normalize())) {
                return Boolean.FALSE;
            }
        }
        for (Path d : unit.generatedDirs()) {
            if (abs.startsWith(d.toAbsolutePath().normalize())) {
                return Boolean.TRUE;
            }
        }
        return null;
    }

    static List<SourceEntry> collectUnitSources(
            Path rootDir,
            UnitModel unit,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        Charset charset = Charset.forName(unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding());
        Map<Path, Boolean> discovered = new TreeMap<>();
        for (Path dir : unit.javaDirs()) {
            collectJavaFiles(dir, false, discovered);
        }
        for (Path dir : unit.generatedDirs()) {
            collectJavaFiles(dir, true, discovered);
        }

        List<SourceEntry> entries = new ArrayList<>(discovered.size());
        for (Map.Entry<Path, Boolean> e : discovered.entrySet()) {
            Path abs = e.getKey().toAbsolutePath().normalize();
            if (deletedFiles.contains(abs)) {
                continue;
            }
            String content;
            if (fileOverrides.containsKey(abs)) {
                content = fileOverrides.get(abs);
            } else {
                try {
                    content = Files.readString(abs, charset);
                } catch (IOException ex) {
                    throw new IllegalStateException("Cannot read source file " + abs + ": " + ex.getMessage(), ex);
                }
            }
            content = normalizeContent(content);
            String rel = relativePath(rootDir, abs);
            JavaFileObject jfo = InMemoryFileManager.inMemorySource(abs.toUri(), content);
            entries.add(new SourceEntry(abs, rel, content, e.getValue(), jfo));
        }
        return entries;
    }

    private static String normalizeContent(String content) {
        // Normalize BOM and CRLF -> LF so javac offsets match FixEdits LF offsets identically.
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
            content = content.substring(1);
        }
        if (content.indexOf('\r') >= 0 && content.contains("\r\n")) {
            content = content.replace("\r\n", "\n");
        }
        return content;
    }

    private static void collectJavaFiles(Path dir, boolean generated, Map<Path, Boolean> out) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .forEach(p -> out.putIfAbsent(p.toAbsolutePath().normalize(), generated));
        } catch (IOException ignored) {
        }
    }

    static CompilerOptions buildCompilerOptions(
            UnitModel unit,
            boolean unitHasModuleInfo,
            List<Path> upstreamClassDirs,
            RunCaches runCaches,
            boolean forceFullAp,
            List<String> notes
    ) {
        var opts = new ArrayList<String>();
        opts.add("-encoding");
        opts.add(unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding());
        opts.add("-Xlint:none");

        var releaseFlag = appendReleaseOption(unit, opts, notes);
        var hasClasspath = appendClasspathOption(unit, unitHasModuleInfo, upstreamClassDirs, runCaches, opts);
        var ap = appendAnnotationProcessorOptions(unit, runCaches, forceFullAp, opts);
        var canPool = appendFilteredCompilerArgs(unit, !unitHasModuleInfo, opts);
        return new CompilerOptions(opts, releaseFlag, hasClasspath, ap.hasProcessorPath(), ap.apFiltered(), canPool);
    }

    private static Integer appendReleaseOption(UnitModel unit, List<String> opts, List<String> notes) {
        var release = unit.release();
        if (release != null) {
            if (release < 8) {
                notes.add("unit " + unit.unitId() + " targets Java " + release + "; analyzing with --release 8");
                release = 8;
            } else if (release > HOST_JAVA_FEATURE) {
                notes.add("unit " + unit.unitId() + " targets Java " + release
                        + " but jakiri runs on Java " + HOST_JAVA_FEATURE + "; analyzing with --release " + HOST_JAVA_FEATURE);
                release = HOST_JAVA_FEATURE;
            }
            opts.add("--release");
            opts.add(Integer.toString(release));
            return release;
        }
        if (unit.sourceCompatibility() != null && !unit.sourceCompatibility().isBlank()) {
            var parsed = parseJavaVersion(unit.sourceCompatibility());
            if (parsed != null && parsed >= 8 && parsed <= HOST_JAVA_FEATURE) {
                var hasAddExports = unit.compilerArgs().stream()
                        .anyMatch(a -> a.startsWith("--add-exports") || a.startsWith("--add-opens"));
                if (!hasAddExports) {
                    opts.add("--release");
                    opts.add(Integer.toString(parsed));
                    return parsed;
                }
            }
        }
        return null;
    }

    private static boolean appendClasspathOption(
            UnitModel unit,
            boolean unitHasModuleInfo,
            List<Path> upstreamClassDirs,
            RunCaches runCaches,
            List<String> opts
    ) {
        var cp = new ArrayList<String>();
        if (unitHasModuleInfo) {
            for (var dir : upstreamClassDirs) {
                if (Files.isDirectory(dir)) {
                    cp.add(dir.toString());
                }
            }
        }
        for (var p : unit.classpath()) {
            if (runCaches.stat(p).exists()) {
                cp.add(p.toString());
            }
        }
        if (cp.isEmpty()) {
            return false;
        }
        opts.add(unitHasModuleInfo ? "--module-path" : "-classpath");
        opts.add(String.join(File.pathSeparator, cp));
        return true;
    }

    private static ApSelection appendAnnotationProcessorOptions(
            UnitModel unit,
            RunCaches runCaches,
            boolean forceFullAp,
            List<String> opts
    ) {
        // Smart annotation processing selection + metadata-only AP fast path.
        var existingApPaths = new ArrayList<Path>();
        var existingApStrings = new ArrayList<String>();
        var anyApDir = false;
        for (var p : unit.annotationProcessorPath()) {
            var meta = runCaches.stat(p);
            if (meta.exists()) {
                existingApPaths.add(p);
                existingApStrings.add(p.toString());
                if (meta.isDirectory()) {
                    anyApDir = true;
                }
            }
        }
        if (existingApPaths.isEmpty()) {
            opts.add("-proc:none");
            return new ApSelection(false, false);
        }

        var hasProcessorPath = false;
        var apFiltered = false;
        List<String> filteredProcessors = null;

        if (anyApDir || hasExplicitProcessorArgs(unit.compilerArgs())) {
            hasProcessorPath = true;
        } else {
            var allProcessors = collectDeclaredProcessors(existingApPaths, runCaches);
            if (allProcessors == null || (forceFullAp && !allProcessors.isEmpty())) {
                hasProcessorPath = true;
            } else if (!allProcessors.isEmpty()) {
                var remaining = allProcessors.stream().filter(proc -> !isMetadataOnlyProcessor(proc)).toList();
                if (remaining.size() == allProcessors.size()) {
                    hasProcessorPath = true;
                } else if (remaining.isEmpty()) {
                    apFiltered = true;
                } else {
                    hasProcessorPath = true;
                    apFiltered = true;
                    filteredProcessors = remaining;
                }
            }
        }

        if (hasProcessorPath) {
            opts.add("-processorpath");
            opts.add(String.join(File.pathSeparator, existingApStrings));
            if (filteredProcessors != null) {
                opts.add("-processor");
                opts.add(String.join(",", filteredProcessors));
            }
            opts.add("-proc:full");
        } else {
            opts.add("-proc:none");
        }
        return new ApSelection(hasProcessorPath, apFiltered);
    }

    /** Returns {@code null} if any AP jar could not be inspected. */
    private static List<String> collectDeclaredProcessors(List<Path> apJars, RunCaches runCaches) {
        var allProcessors = new ArrayList<String>();
        var seen = new TreeSet<String>();
        for (var jar : apJars) {
            var declared = runCaches.readApServices(jar);
            if (declared == UNREADABLE_AP_JAR) {
                return null;
            }
            for (var proc : declared) {
                if (seen.add(proc)) {
                    allProcessors.add(proc);
                }
            }
        }
        return allProcessors;
    }

    private static boolean appendFilteredCompilerArgs(UnitModel unit, boolean canPool, List<String> opts) {
        for (var arg : unit.compilerArgs()) {
            if (!arg.equals("-Werror") && !arg.startsWith("-Xlint")) {
                opts.add(arg);
                if (canPool && isFileManagerMutatingArg(arg)) {
                    canPool = false;
                }
            }
        }
        return canPool;
    }

    private static boolean hasExplicitProcessorArgs(List<String> compilerArgs) {
        for (String arg : compilerArgs) {
            if (arg.equals("-processor") || arg.startsWith("-proc:") || arg.equals("-processorpath")
                    || arg.equals("--processor-path") || arg.equals("--processor-module-path")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFileManagerMutatingArg(String arg) {
        return arg.startsWith("--patch-module")
                || arg.equals("--module-path")
                || arg.equals("-p")
                || arg.equals("--upgrade-module-path")
                || arg.equals("--system")
                || arg.equals("--processor-module-path")
                || arg.equals("-sourcepath")
                || arg.equals("--source-path")
                || arg.equals("--release");
    }

    private static boolean isMetadataOnlyProcessor(String fqName) {
        for (int i = 0, n = METADATA_ONLY_AP_PREFIXES.size(); i < n; i++) {
            if (fqName.startsWith(METADATA_ONLY_AP_PREFIXES.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> inspectApJar(Path jarPath) {
        try (var zip = new ZipFile(jarPath.toFile())) {
            ZipEntry entry = zip.getEntry(AP_SERVICE_RESOURCE);
            if (entry == null) {
                return List.of();
            }
            var processors = new ArrayList<String>();
            try (var reader = new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int hash = line.indexOf('#');
                    if (hash >= 0) {
                        line = line.substring(0, hash);
                    }
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        processors.add(trimmed);
                    }
                }
            }
            return List.copyOf(processors);
        } catch (IOException e) {
            return UNREADABLE_AP_JAR;
        }
    }

    static void pushStdoutRedirect() {
        synchronized (STDOUT_LOCK) {
            if (stdoutRedirectDepth == 0) {
                savedStdout = System.out;
                System.setOut(System.err);
            }
            stdoutRedirectDepth++;
        }
    }

    static void popStdoutRedirect() {
        synchronized (STDOUT_LOCK) {
            stdoutRedirectDepth--;
            if (stdoutRedirectDepth == 0 && savedStdout != null) {
                System.setOut(savedStdout);
                savedStdout = null;
            }
        }
    }

    static Integer effectiveRelease(UnitModel unit) {
        if (unit.release() != null) return unit.release();
        var raw = unit.targetCompatibility() != null ? unit.targetCompatibility() : unit.sourceCompatibility();
        return raw != null ? parseJavaVersion(raw) : null;
    }

    static void parseDeferredModuleInfo(List<SourceEntry> entries, AstExtractor.Collector out) {
        out.hasModuleInfo = true;
        for (var e : entries) {
            var stripped = e.content().replaceAll("/\\*[\\s\\S]*?\\*/", "").replaceAll("//[^\n]*", "");
            var m = DEFERRED_EXPORT_PAT.matcher(stripped);
            while (m.find()) {
                out.jpmsExportedPackages.add(m.group(1));
            }
            var pm = DEFERRED_PROVIDES_PAT.matcher(stripped);
            while (pm.find()) {
                out.jpmsServiceProviders.add(pm.group(1));
                for (var impl : pm.group(2).split(",")) {
                    var t = impl.trim();
                    if (!t.isEmpty()) out.jpmsServiceProviders.add(t);
                }
            }
        }
    }

    private static Integer parseJavaVersion(String raw) {
        String s = raw.trim();
        if (s.startsWith("1.")) {
            s = s.substring(2);
        }
        int dot = s.indexOf('.');
        if (dot >= 0) {
            s = s.substring(0, dot);
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static List<String> collectErrors(Path rootDir, DiagnosticCollector<JavaFileObject> diagnostics) {
        List<String> errors = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                String loc = "<compiler>";
                if (d.getSource() != null) {
                    var uri = d.getSource().toUri();
                    var fileLabel = "file".equals(uri.getScheme())
                            ? relativePath(rootDir, Path.of(uri))
                            : d.getSource().getName();
                    loc = fileLabel + ":" + d.getLineNumber() + ":" + d.getColumnNumber();
                }
                errors.add(loc + ": " + d.getMessage(Locale.ROOT));
                if (errors.size() >= MAX_REPORTED_ERRORS) {
                    break;
                }
            }
        }
        return errors;
    }

    static boolean hasAnyModuleInfo(
            List<UnitModel> units,
            Set<Path> deletedFiles,
            Map<String, List<SourceEntry>> baselineSources
    ) {
        for (var u : units) {
            if (baselineSources != null) {
                for (var se : baselineSources.getOrDefault(u.unitId(), List.of())) {
                    if (se.path().getFileName().toString().equals("module-info.java")
                            && !deletedFiles.contains(se.path())) {
                        return true;
                    }
                }
            } else {
                for (var dir : u.javaDirs()) {
                    var mi = dir.resolve("module-info.java").toAbsolutePath().normalize();
                    if (Files.isRegularFile(mi) && !deletedFiles.contains(mi)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static Path writeExplodedClasses(Path scratchRoot, String unitId, Map<String, byte[]> bytecode) {
        var safe = unitId.replace(':', '_').replace('/', '_');
        var outDir = scratchRoot.resolve(safe);
        try {
            Files.createDirectories(outDir);
            for (var e : bytecode.entrySet()) {
                var rel = e.getKey().replace('.', '/') + ".class";
                var target = outDir.resolve(rel);
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                Files.write(target, e.getValue());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write JPMS class cache for " + unitId + ": " + e.getMessage(), e);
        }
        return outDir;
    }

    static void deleteRecursively(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    static ClasspathTraits detectTraits(UnitModel unit, RunCaches runCaches) {
        boolean reflective = false;
        boolean daggerOrGuice = false;
        List<Path> all = new ArrayList<>(unit.classpath());
        all.addAll(unit.annotationProcessorPath());
        for (Path p : all) {
            String name = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.contains("jackson-databind") || name.contains("gson-") || name.contains("moshi-")
                    || name.contains("hibernate-core") || name.contains("jakarta.persistence")
                    || name.contains("javax.persistence") || name.contains("spring-data-")) {
                reflective = true;
            }
            if (name.startsWith("dagger-") || name.startsWith("guice-")) {
                daggerOrGuice = true;
            }
        }
        boolean hasLombok = detectLombok(unit.annotationProcessorPath(), runCaches);
        int langLevel = resolveLanguageLevel(unit);
        return new ClasspathTraits(reflective, daggerOrGuice, hasLombok, langLevel);
    }

    private static boolean detectLombok(List<Path> apPath, RunCaches runCaches) {
        for (Path p : apPath) {
            String name = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (isLombokJarName(name)) {
                return true;
            }
            FileMeta meta = runCaches.stat(p);
            if (meta.exists() && !meta.isDirectory()) {
                for (String proc : runCaches.readApServices(p)) {
                    if (proc.startsWith("lombok.")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isLombokJarName(String lowerName) {
        if (lowerName.equals("lombok.jar")) {
            return true;
        }
        return lowerName.startsWith("lombok-")
                && lowerName.endsWith(".jar")
                && lowerName.length() > "lombok-.jar".length()
                && Character.isDigit(lowerName.charAt("lombok-".length()));
    }

    private static int resolveLanguageLevel(UnitModel unit) {
        if (unit.release() != null) {
            return unit.release();
        }
        if (unit.sourceCompatibility() != null && !unit.sourceCompatibility().isBlank()) {
            var parsed = parseJavaVersion(unit.sourceCompatibility());
            if (parsed != null) {
                return parsed;
            }
        }
        return HOST_JAVA_FEATURE;
    }

    static UnitFacts emptyUnitFacts(UnitModel unit, RunCaches runCaches) {
        ClasspathTraits t = detectTraits(unit, runCaches);
        return new UnitFacts(
                unit.unitId(), unit.projectPath(), unit.sourceSet(), unit.isTest(), unit.isLibrary(),
                t.hasReflectiveSerializer(), t.hasDaggerOrGuice(), t.hasLombok(), t.effectiveLanguageLevel(),
                false, Set.of(), Set.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), Set.of(), List.of(), List.of(), List.of()
        );
    }

    private static String relativePath(Path rootDir, Path abs) {
        Path normRoot = rootDir.toAbsolutePath().normalize();
        Path normAbs = abs.toAbsolutePath().normalize();
        if (normAbs.startsWith(normRoot)) {
            return normRoot.relativize(normAbs).toString().replace('\\', '/');
        }
        return normAbs.toString().replace('\\', '/');
    }
}
