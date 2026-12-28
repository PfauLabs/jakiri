package io.pfaulabs.jakiri.semantic;

import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.flow.CodeUnit;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.UnitCache.FileMeta;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Compiler option assembly, annotation-processor selection, classpath trait detection, diagnostic
/// formatting, and stdout redirection shared by [JavacBatchRunner].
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
            "com.google.auto.service.processor.");

    private static final Set<String> FM_MUTATING_FLAGS = Set.of(
            "--patch-module",
            "--module-path",
            "--upgrade-module-path",
            "--system",
            "--processor-module-path",
            "--source-path",
            "--module-source-path",
            "--release",
            "-p",
            "-sourcepath",
            "-bootclasspath",
            "-endorseddirs",
            "-extdirs",
            "-d",
            "-s",
            "-h");

    private static final Object STDOUT_LOCK = new Object();
    private static int stdoutRedirectDepth = 0;
    private static @Nullable PrintStream savedStdout = null;

    record CompilerOptions(
            List<String> options,
            @Nullable Integer releaseFlag,
            boolean hasClasspath,
            boolean hasProcessorPath,
            boolean apFiltered,
            boolean canPoolFileManager) {}

    record ClasspathTraits(List<String> classpathJarNames, boolean hasLombok, int effectiveLanguageLevel) {}

    private sealed interface ApScan permits ApScan.Ok, ApScan.Unreadable {
        record Ok(List<String> processors) implements ApScan {}

        enum Unreadable implements ApScan {
            INSTANCE
        }
    }

    private record ApSelection(boolean hasProcessorPath, boolean apFiltered) {}

    static final class RunCaches {
        private final ConcurrentHashMap<Path, FileMeta> fileMeta = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Path, ApScan> apServices = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Path, Optional<String>> contents = new ConcurrentHashMap<>();

        FileMeta stat(Path path) {
            return UnitCache.statCached(path, fileMeta);
        }

        /// See [JarContent#hash] and [UnitCache#dirContent].
        @Nullable String content(Path path) {
            return contents.computeIfAbsent(
                            path,
                            p -> Optional.ofNullable(
                                    stat(p).isDirectory() ? UnitCache.dirContent(p) : JarContent.hash(p)))
                    .orElse(null);
        }

        private ApScan readApServices(Path jarPath) {
            return apServices.computeIfAbsent(jarPath, JavacOptions::inspectApJar);
        }
    }

    private record ClasspathResult(
            boolean hasClasspath, @Nullable String patchedModuleName) {}

    static CompilerOptions buildCompilerOptions(
            UnitModel unit,
            boolean unitHasModuleInfo,
            @Nullable String unitModuleName,
            List<JpmsScratch.UpstreamClassDir> upstreamClassDirs,
            RunCaches runCaches,
            boolean forceFullAp,
            List<String> notes) {
        var opts = new ArrayList<String>();
        opts.add("-encoding");
        opts.add(unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding());
        opts.add("-Xlint:none");

        var releaseFlag = appendReleaseOption(unit, opts, notes);
        var cpResult =
                appendClasspathOption(unit, unitHasModuleInfo, unitModuleName, upstreamClassDirs, runCaches, opts);
        var ap = appendAnnotationProcessorOptions(unit, runCaches, forceFullAp, opts);
        var canPool = appendFilteredCompilerArgs(unit, !unitHasModuleInfo, cpResult.patchedModuleName(), opts);
        return new CompilerOptions(
                opts, releaseFlag, cpResult.hasClasspath(), ap.hasProcessorPath(), ap.apFiltered(), canPool);
    }

    static int resolveWorkerCount(int unitCount) {
        if (unitCount <= 1) return 1;
        var env = System.getenv("JAKIRI_JOBS");
        if (env != null && !env.isBlank()) {
            try {
                int parsed = Integer.parseInt(env.trim());
                if (parsed > 0) return Math.min(parsed, unitCount);
            } catch (NumberFormatException ignored) {
                // ignore invalid JAKIRI_JOBS value and fall back to default worker count
            }
        }
        int defaultWorkers = Math.min(Math.max(2, Runtime.getRuntime().availableProcessors() / 2), 6);
        return Math.min(defaultWorkers, unitCount);
    }

    static String readCharContentSafe(JavaFileObject jfo) {
        try {
            var cs = jfo.getCharContent(true);
            return cs == null ? "" : UnitSourceLoader.normalizeContent(cs.toString());
        } catch (IOException ignored) {
            return "";
        }
    }

    static ExecutorService createCacheWriter(int queueCapacity) {
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                r -> {
                    var t = new Thread(r, "jakiri-cache-writer");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    static void shutdownExecutor(ExecutorService executor) {
        executor.shutdownNow();
        var wasInterrupted = Thread.interrupted();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ie) {
            wasInterrupted = true;
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static void drainCacheWriter(ExecutorService cacheWriter) {
        if (Thread.currentThread().isInterrupted()) {
            cacheWriter.shutdownNow();
            return;
        }
        cacheWriter.shutdown();
        try {
            if (!cacheWriter.awaitTermination(30, TimeUnit.SECONDS)) {
                cacheWriter.shutdownNow();
            }
        } catch (InterruptedException ie) {
            cacheWriter.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    static <T> T withStdoutRedirected(Supplier<T> action) {
        synchronized (STDOUT_LOCK) {
            if (stdoutRedirectDepth == 0) {
                savedStdout = System.out;
                System.setOut(System.err);
            }
            stdoutRedirectDepth++;
        }
        try {
            return action.get();
        } finally {
            synchronized (STDOUT_LOCK) {
                stdoutRedirectDepth--;
                if (stdoutRedirectDepth == 0 && savedStdout != null) {
                    System.setOut(savedStdout);
                    savedStdout = null;
                }
            }
        }
    }

    static @Nullable Integer effectiveRelease(UnitModel unit) {
        if (unit.release() != null) {
            return unit.release();
        }
        var raw = unit.targetCompatibility() != null
                        && !unit.targetCompatibility().isBlank()
                ? unit.targetCompatibility()
                : unit.sourceCompatibility();
        return raw != null && !raw.isBlank() ? parseJavaVersion(raw) : null;
    }

    static List<String> collectErrors(
            Path normRootDir, DiagnosticCollector<? extends @Nullable JavaFileObject> diagnostics) {
        var errors = new ArrayList<String>();
        for (var d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                var loc = "<compiler>";
                var source = d.getSource();
                if (source != null) {
                    var uri = source.toUri();
                    var fileLabel = Objects.equals(uri.getScheme(), "file")
                            ? UnitSourceLoader.relativePath(normRootDir, Path.of(uri))
                            : source.getName();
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

    static ClasspathTraits detectTraits(UnitModel unit, RunCaches runCaches) {
        var jarNames = new TreeSet<String>();
        for (var p : unit.classpath()) {
            addJarName(p, jarNames);
        }
        for (var p : unit.annotationProcessorPath()) {
            addJarName(p, jarNames);
        }
        boolean hasLombok = detectLombok(unit.annotationProcessorPath(), runCaches);
        int langLevel = resolveLanguageLevel(unit);
        return new ClasspathTraits(List.copyOf(jarNames), hasLombok, langLevel);
    }

    static UnitFacts emptyUnitFacts(UnitModel unit, RunCaches runCaches) {
        var t = detectTraits(unit, runCaches);
        return UnitFacts.builder()
                .unitId(unit.unitId())
                .projectPath(unit.projectPath())
                .sourceSet(unit.sourceSet())
                .isTest(unit.isTest())
                .isLibrary(unit.isLibrary())
                .dependencies(unit.dependencies())
                .externalArtifacts(unit.externalArtifacts())
                .testSelections(unit.testSelections())
                .classpathJarNames(t.classpathJarNames())
                .hasLombok(t.hasLombok())
                .effectiveLanguageLevel(t.effectiveLanguageLevel())
                .build();
    }

    private static @Nullable Integer appendReleaseOption(UnitModel unit, List<String> opts, List<String> notes) {
        var release = unit.release();
        if (release != null) {
            if (release < 8) {
                notes.add("unit " + unit.unitId() + " targets Java " + release + "; analyzing with --release 8");
                release = 8;
            } else if (release > HOST_JAVA_FEATURE) {
                notes.add("unit " + unit.unitId() + " targets Java " + release
                        + " but jakiri runs on Java " + HOST_JAVA_FEATURE + "; analyzing with --release "
                        + HOST_JAVA_FEATURE);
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

    private static ClasspathResult appendClasspathOption(
            UnitModel unit,
            boolean unitHasModuleInfo,
            @Nullable String unitModuleName,
            List<JpmsScratch.UpstreamClassDir> upstreamClassDirs,
            RunCaches runCaches,
            List<String> opts) {
        var cp = new ArrayList<String>();
        var patchDirs = new ArrayList<String>();
        var sameProjectPrefix = unit.projectPath() + "/";
        if (unitHasModuleInfo) {
            for (var up : upstreamClassDirs) {
                var dir = up.dir();
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                var upModule = JpmsScratch.readCompiledModuleName(dir);
                var sameProjectNonModular = upModule == null && up.unitId().startsWith(sameProjectPrefix);
                if (unitModuleName != null && (unitModuleName.equals(upModule) || sameProjectNonModular)) {
                    patchDirs.add(dir.toString());
                } else {
                    cp.add(dir.toString());
                }
            }
        }
        for (var p : unit.classpath()) {
            if (runCaches.stat(p).exists()) {
                cp.add(p.toString());
            }
        }
        String patchedModule = null;
        if (unitModuleName != null && !patchDirs.isEmpty()) {
            opts.add("--patch-module");
            opts.add(unitModuleName + "=" + String.join(File.pathSeparator, patchDirs));
            patchedModule = unitModuleName;
        }
        if (cp.isEmpty()) {
            return new ClasspathResult(!patchDirs.isEmpty(), patchedModule);
        }
        opts.add(unitHasModuleInfo ? "--module-path" : "-classpath");
        opts.add(String.join(File.pathSeparator, cp));
        return new ClasspathResult(true, patchedModule);
    }

    private static ApSelection appendAnnotationProcessorOptions(
            UnitModel unit, RunCaches runCaches, boolean forceFullAp, List<String> opts) {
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
                var remaining = allProcessors.stream()
                        .filter(proc -> !isMetadataOnlyProcessor(proc))
                        .toList();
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
            var classpath = new LinkedHashSet<>(unit.classpath());
            if (!anyApDir && classpath.containsAll(existingApPaths)) {
                // Processors from the classpath find the classes that they need there.
                existingApPaths.forEach(classpath::remove);
                classpath.stream()
                        .filter(p -> runCaches.stat(p).exists())
                        .forEach(p -> existingApStrings.add(p.toString()));
            }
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

    /// Returns `null` if any AP jar could not be inspected.
    private static @Nullable List<String> collectDeclaredProcessors(List<Path> apJars, RunCaches runCaches) {
        var allProcessors = new ArrayList<String>();
        var seen = new TreeSet<String>();
        for (var jar : apJars) {
            switch (runCaches.readApServices(jar)) {
                case ApScan.Unreadable ignored -> {
                    return null;
                }
                case ApScan.Ok ok -> {
                    for (var proc : ok.processors()) {
                        if (seen.add(proc)) {
                            allProcessors.add(proc);
                        }
                    }
                }
            }
        }
        return allProcessors;
    }

    private static boolean appendFilteredCompilerArgs(
            UnitModel unit, boolean canPool, @Nullable String patchedModuleName, List<String> opts) {
        var args = unit.compilerArgs();
        var duplicatePatchPrefix = patchedModuleName != null ? patchedModuleName + "=" : null;
        for (int i = 0; i < args.size(); i++) {
            var arg = args.get(i);
            if (arg.equals("-Werror") || arg.startsWith("-Xlint")) {
                continue;
            }
            if (duplicatePatchPrefix != null) {
                if (arg.startsWith("--patch-module=" + duplicatePatchPrefix)) {
                    continue;
                }
                if (arg.equals("--patch-module")
                        && i + 1 < args.size()
                        && args.get(i + 1).startsWith(duplicatePatchPrefix)) {
                    i++;
                    continue;
                }
            }
            opts.add(arg);
            if (canPool && isFileManagerMutatingArg(arg)) {
                canPool = false;
            }
        }
        return canPool;
    }

    private static boolean hasExplicitProcessorArgs(List<String> compilerArgs) {
        for (var arg : compilerArgs) {
            if (arg.equals("-processor")
                    || arg.startsWith("-proc:")
                    || arg.equals("-processorpath")
                    || arg.equals("--processor-path")
                    || arg.equals("--processor-module-path")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFileManagerMutatingArg(String arg) {
        var eq = arg.indexOf('=');
        var flag = eq >= 0 && arg.startsWith("--") ? arg.substring(0, eq) : arg;
        return FM_MUTATING_FLAGS.contains(flag);
    }

    private static boolean isMetadataOnlyProcessor(String fqName) {
        for (var prefix : METADATA_ONLY_AP_PREFIXES) {
            if (fqName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static ApScan inspectApJar(Path jarPath) {
        try (var zip = new ZipFile(jarPath.toFile())) {
            var entry = zip.getEntry(AP_SERVICE_RESOURCE);
            if (entry == null) {
                return new ApScan.Ok(List.of());
            }
            var processors = new ArrayList<String>();
            try (var reader =
                    new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int hash = line.indexOf('#');
                    if (hash >= 0) {
                        line = line.substring(0, hash);
                    }
                    var trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        processors.add(trimmed);
                    }
                }
            }
            return new ApScan.Ok(List.copyOf(processors));
        } catch (IOException e) {
            return ApScan.Unreadable.INSTANCE;
        }
    }

    private static @Nullable Integer parseJavaVersion(String raw) {
        var s = raw.trim();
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

    private static void addJarName(Path p, Set<String> jarNames) {
        var fileName = p.getFileName();
        if (fileName == null) {
            return;
        }
        var name = fileName.toString().toLowerCase(Locale.ROOT);
        if (!name.isEmpty()) {
            jarNames.add(name);
        }
    }

    private static boolean detectLombok(List<Path> apPath, RunCaches runCaches) {
        for (var p : apPath) {
            var fileName = p.getFileName();
            var name = fileName == null ? "" : fileName.toString().toLowerCase(Locale.ROOT);
            if (isLombokJarName(name)) {
                return true;
            }
            var meta = runCaches.stat(p);
            if (meta.exists() && !meta.isDirectory() && runCaches.readApServices(p) instanceof ApScan.Ok ok) {
                for (var proc : ok.processors()) {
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
        var rel = effectiveRelease(unit);
        return rel != null ? rel : HOST_JAVA_FEATURE;
    }

    static boolean hasUnexpectedGenerated(@Nullable UnitFacts partial) {
        if (partial == null) return false;
        for (var f : partial.files()) {
            if (f.isGenerated() && f.path().startsWith("generated/")) {
                return true;
            }
        }
        return false;
    }

    static UnitFacts mergeUnitFacts(UnitFacts base, @Nullable UnitFacts partial, Set<String> replacedFiles) {
        var removedClassKeys = new TreeSet<String>();
        for (var d : base.declarations()) {
            if (replacedFiles.contains(d.pos().file())) {
                removedClassKeys.add(d.key());
            }
        }
        return base.toBuilder()
                .files(mergeByFile(base, partial, replacedFiles, UnitFacts::files, Facts.FileFact::path))
                .declarations(mergeByKey(
                        base.declarations(),
                        partial != null ? partial.declarations() : List.of(),
                        replacedFiles,
                        d -> d.pos().file(),
                        Comparator.comparing(Facts.DeclFact::key).thenComparing(Facts.DeclFact::pos)))
                .references(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::references,
                        r -> r.pos().file()))
                .calls(mergeByFile(base, partial, replacedFiles, UnitFacts::calls, Facts.CallFact::file))
                .catches(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::catches,
                        c -> c.pos().file()))
                .blockingCalls(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::blockingCalls,
                        b -> b.pos().file()))
                .timeCalls(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::timeCalls,
                        t -> t.pos().file()))
                .packageDeps(
                        mergeByFile(base, partial, replacedFiles, UnitFacts::packageDeps, Facts.PackageDepFact::file))
                .throwSites(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::throwSites,
                        t -> t.pos().file()))
                .messageMatches(mergeByFile(
                        base,
                        partial,
                        replacedFiles,
                        UnitFacts::messageMatches,
                        m -> m.matchPos().file()))
                .classStructures(mergeByKey(
                        base.classStructures(),
                        partial != null ? partial.classStructures() : List.of(),
                        removedClassKeys,
                        Facts.ClassStructureFact::classKey,
                        Comparator.comparing(Facts.ClassStructureFact::classKey)))
                .flow(base.flow().replaceFiles(replacedFiles, partial != null ? partial.flow() : CodeUnit.EMPTY))
                .build();
    }

    static Map<String, Set<String>> mergeStringLiterals(
            Map<String, Set<String>> base, @Nullable Map<String, Set<String>> partial, Set<String> replacedFiles) {
        var merged = new TreeMap<>(base);
        for (var f : replacedFiles) {
            merged.remove(f);
        }
        if (partial != null) {
            merged.putAll(partial);
        }
        return merged;
    }

    private static <T> List<T> mergeByFile(
            UnitFacts base,
            @Nullable UnitFacts partial,
            Set<String> replacedFiles,
            Function<UnitFacts, List<T>> getter,
            Function<T, String> fileOf) {
        return mergeByKey(
                getter.apply(base),
                partial != null ? getter.apply(partial) : List.of(),
                replacedFiles,
                fileOf,
                Comparator.comparing(fileOf));
    }

    private static <T> List<T> mergeByKey(
            List<T> base, List<T> partial, Set<String> removedKeys, Function<T, String> keyOf, Comparator<T> order) {
        var out = new ArrayList<T>(base.size() + partial.size());
        for (var item : base) {
            if (!removedKeys.contains(keyOf.apply(item))) {
                out.add(item);
            }
        }
        out.addAll(partial);
        out.sort(order);
        return out;
    }

    static void rethrowFailure(Throwable failure) {
        if (failure instanceof CompilationException ce) throw ce;
        if (failure instanceof RuntimeException re) throw re;
        if (failure instanceof Error err) throw err;
        throw new IllegalStateException("Unit extraction failed: " + failure.getMessage(), failure);
    }

    static @Nullable String resolveExternalTypeOrigin(
            TypeElement te,
            Trees trees,
            Elements elements,
            InMemoryFileManager fm,
            boolean hasModuleInfo,
            @Nullable Path jpmsScratch,
            Map<TypeElement, String> cache) {
        var cached = cache.get(te);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String origin = null;
        if (trees.getPath(te) == null) {
            var mod = elements.getModuleOf(te);
            var modName =
                    mod != null && !mod.isUnnamed() ? mod.getQualifiedName().toString() : "";
            var isJdkModule =
                    !modName.isEmpty() && (!hasModuleInfo || modName.startsWith("java.") || modName.startsWith("jdk."));
            if (!isJdkModule) {
                var binaryName = elements.getBinaryName(te);
                if (binaryName != null && !binaryName.isEmpty()) {
                    origin = fm.resolveExternalClassOrigin(binaryName.toString(), modName, hasModuleInfo, jpmsScratch);
                }
            }
        }
        cache.put(te, origin == null ? "" : origin);
        return origin;
    }
}
