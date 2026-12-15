package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import io.github.onemorelint.jakiri.semantic.BuildModel.UnitModel;
import io.github.onemorelint.jakiri.semantic.Facts.ExternalRefs;
import io.github.onemorelint.jakiri.semantic.Facts.ProgramFacts;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Runs {@link JavacTask} across every unit of a {@link BuildModel} in topological order
 * using an in-memory file manager, extracting deterministic {@link ProgramFacts} without
 * writing into the analyzed project.
 */
public final class JavacExtractor {
    private static final int MAX_REPORTED_ERRORS = 30;
    private static final int HOST_JAVA_FEATURE = Runtime.version().feature();

    private JavacExtractor() {}

    public static ProgramFacts extract(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                    "No system Java compiler available; jakiri requires a JDK 21+ (not a JRE)"
            );
        }

        var ordered = topologicalOrder(model.units());
        var anyModuleInfo = hasAnyModuleInfo(ordered, deletedFiles);
        Path jpmsScratch = null;
        if (anyModuleInfo) {
            try {
                jpmsScratch = Files.createTempDirectory("jakiri-jpms-");
            } catch (IOException e) {
                throw new IllegalStateException("Cannot create JPMS scratch directory: " + e.getMessage(), e);
            }
        }
        try {
            var unitBytecode = new TreeMap<String, Map<String, byte[]>>();
            var unitClassDirs = new TreeMap<String, Path>();
            var unitFacts = new ArrayList<UnitFacts>();
            var allStringLiteralFqNames = new TreeSet<String>();
            var notes = new ArrayList<>(model.notes());

            for (var unit : ordered) {
                var upstream = collectUpstreamBytecode(unit, ordered, unitBytecode);
                var upstreamDirs = collectUpstreamClassDirs(unit, ordered, unitClassDirs);
                var res = runUnit(
                        compiler, model.rootDir(), unit, upstream, upstreamDirs,
                        fileOverrides, deletedFiles, true, notes
                );
                unitBytecode.put(unit.unitId(), res.bytecode());
                if (jpmsScratch != null && !res.bytecode().isEmpty()) {
                    unitClassDirs.put(unit.unitId(), writeExplodedClasses(jpmsScratch, unit.unitId(), res.bytecode()));
                }
                if (res.facts() != null) {
                    unitFacts.add(res.facts());
                    allStringLiteralFqNames.addAll(res.stringLiteralFqNames());
                }
            }

            var externalRefs = ExternalScanner.scan(model, allStringLiteralFqNames);
            unitFacts.sort(Comparator.comparing(UnitFacts::unitId));

            return new ProgramFacts(
                    Facts.FORMAT_VERSION,
                    unitFacts,
                    model.excludedProjects(),
                    model.usedByExcluded(),
                    model.mainClasses(),
                    model.manifestClasses(),
                    externalRefs,
                    notes
            );
        } finally {
            if (jpmsScratch != null) {
                deleteRecursively(jpmsScratch);
            }
        }
    }

    /**
     * Fast diagnostics-only compilation over an in-memory source overlay, used by {@code jakiri fix}
     * to verify candidate edits and bisect breaking changes without touching disk or Gradle.
     */
    public static List<String> diagnose(
            BuildModel model,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return List.of("No system Java compiler available");
        }
        var ordered = topologicalOrder(model.units());
        var anyModuleInfo = hasAnyModuleInfo(ordered, deletedFiles);
        Path jpmsScratch = null;
        if (anyModuleInfo) {
            try {
                jpmsScratch = Files.createTempDirectory("jakiri-jpms-");
            } catch (IOException e) {
                return List.of("Cannot create JPMS scratch directory: " + e.getMessage());
            }
        }
        try {
            var unitBytecode = new TreeMap<String, Map<String, byte[]>>();
            var unitClassDirs = new TreeMap<String, Path>();
            var notes = new ArrayList<String>();

            for (var unit : ordered) {
                var upstream = collectUpstreamBytecode(unit, ordered, unitBytecode);
                var upstreamDirs = collectUpstreamClassDirs(unit, ordered, unitClassDirs);
                try {
                    var res = runUnit(
                            compiler, model.rootDir(), unit, upstream, upstreamDirs,
                            fileOverrides, deletedFiles, false, notes
                    );
                    unitBytecode.put(unit.unitId(), res.bytecode());
                    if (jpmsScratch != null && !res.bytecode().isEmpty()) {
                        unitClassDirs.put(unit.unitId(), writeExplodedClasses(jpmsScratch, unit.unitId(), res.bytecode()));
                    }
                } catch (CompilationException ce) {
                    return ce.errors();
                }
            }
            return List.of();
        } finally {
            if (jpmsScratch != null) {
                deleteRecursively(jpmsScratch);
            }
        }
    }

    private record UnitExtractionResult(
            UnitFacts facts,
            Map<String, byte[]> bytecode,
            Set<String> stringLiteralFqNames
    ) {}

    private record SourceEntry(
            Path path,
            String relPath,
            String content,
            boolean generated,
            JavaFileObject fileObject
    ) {}

    private static UnitExtractionResult runUnit(
            JavaCompiler compiler,
            Path rootDir,
            UnitModel unit,
            Map<String, byte[]> upstreamClasses,
            List<Path> upstreamClassDirs,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles,
            boolean extractFacts,
            List<String> notes
    ) {
        var sources = collectUnitSources(rootDir, unit, fileOverrides, deletedFiles);
        if (sources.isEmpty()) {
            UnitFacts emptyFacts = extractFacts ? emptyUnitFacts(unit) : null;
            return new UnitExtractionResult(emptyFacts, Map.of(), Set.of());
        }

        var effectiveRel = effectiveRelease(unit);
        var moduleInfoEntries = sources.stream()
                .filter(s -> s.path().getFileName().toString().equals("module-info.java"))
                .toList();
        var compileModuleInfo = !moduleInfoEntries.isEmpty() && (effectiveRel == null || effectiveRel >= 9);
        var compileSources = compileModuleInfo
                ? sources
                : sources.stream().filter(s -> !s.path().getFileName().toString().equals("module-info.java")).toList();
        if (compileSources.isEmpty()) {
            UnitFacts emptyFacts = extractFacts ? emptyUnitFacts(unit) : null;
            return new UnitExtractionResult(emptyFacts, Map.of(), Set.of());
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var stdFm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8);

        try (var fm = new InMemoryFileManager(stdFm, compileModuleInfo ? Map.of() : upstreamClasses)) {
            var options = buildCompilerOptions(unit, compileModuleInfo, upstreamClassDirs, notes);
            var compilationUnits = compileSources.stream().map(SourceEntry::fileObject).toList();
            var prevOut = System.out;
            System.setOut(System.err);
            try {
                var task = (JavacTask) compiler.getTask(java.io.Writer.nullWriter(), fm, diagnostics, options, null, compilationUnits);

                var parsed = task.parse();
                task.analyze();

                var errors = collectErrors(rootDir, diagnostics);
                if (!errors.isEmpty()) {
                    throw new CompilationException(
                            "javac failed for unit " + unit.unitId() + " with " + errors.size() + " error(s)",
                            errors
                    );
                }

                UnitFacts uf = null;
                Set<String> stringLiteralFqNames = Set.of();
                if (extractFacts) {
                    var byUri = new TreeMap<String, SourceEntry>();
                    for (var se : sources) {
                        byUri.put(se.fileObject().toUri().toString(), se);
                    }

                    // Extract AST facts BEFORE task.generate(), which closes javac's internal Context.
                    var trees = Trees.instance(task);
                    var extractor = new AstExtractor(trees, task.getElements(), task.getTypes());
                    var collector = new AstExtractor.Collector();
                    if (!compileModuleInfo && !moduleInfoEntries.isEmpty()) {
                        parseDeferredModuleInfo(moduleInfoEntries, collector);
                    }

                    for (var cu : parsed) {
                        var uri = cu.getSourceFile().toUri().toString();
                        var se = byUri.get(uri);
                        if (se != null) {
                            extractor.extractFile(cu, se.relPath(), se.content(), unit.isTest(), se.generated(), collector);
                        } else {
                            var genContent = readCharContentSafe(cu.getSourceFile());
                            var genPath = "generated/" + cu.getSourceFile().getName();
                            extractor.extractFile(cu, genPath, genContent, unit.isTest(), true, collector);
                        }
                    }

                    collector.files.sort(Comparator.comparing(Facts.FileFact::path));
                    collector.declarations.sort(Comparator.comparing(Facts.DeclFact::key).thenComparing(Facts.DeclFact::pos));

                    var traits = detectTraits(unit);
                    uf = new UnitFacts(
                            unit.unitId(),
                            unit.projectPath(),
                            unit.sourceSet(),
                            unit.isTest(),
                            unit.isLibrary(),
                            traits.hasReflectiveSerializer(),
                            traits.hasDaggerOrGuice(),
                            traits.hasSpring(),
                            traits.hasLombok(),
                            collector.hasModuleInfo,
                            collector.jpmsExportedPackages,
                            collector.jpmsServiceProviders,
                            collector.files,
                            collector.declarations,
                            collector.references,
                            collector.calls,
                            collector.catches,
                            collector.blockingCalls,
                            collector.timeCalls,
                            collector.packageDeps,
                            collector.configClassFqNames,
                            collector.throwSites,
                            collector.messageMatches
                    );
                    stringLiteralFqNames = collector.stringLiteralFqNames;
                }

                // Generate in-memory .class files so downstream units compile against this unit.
                task.generate();
                errors = collectErrors(rootDir, diagnostics);
                if (!errors.isEmpty()) {
                    throw new CompilationException(
                            "javac code generation failed for unit " + unit.unitId(),
                            errors
                    );
                }

                return new UnitExtractionResult(uf, fm.compiledClasses(), stringLiteralFqNames);
            } finally {
                System.setOut(prevOut);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to compile unit " + unit.unitId() + ": " + e.getMessage(), e);
        }
    }

    private static List<SourceEntry> collectUnitSources(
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

        List<SourceEntry> entries = new ArrayList<>();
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
            // Normalize BOM and CRLF -> LF so javac offsets match FixEdits LF offsets identically.
            if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
                content = content.substring(1);
            }
            if (content.contains("\r\n")) {
                content = content.replace("\r\n", "\n");
            }
            String rel = relativePath(rootDir, abs);
            JavaFileObject jfo = InMemoryFileManager.inMemorySource(abs.toUri(), content);
            entries.add(new SourceEntry(abs, rel, content, e.getValue(), jfo));
        }
        return entries;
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

    private static List<String> buildCompilerOptions(
            UnitModel unit,
            boolean unitHasModuleInfo,
            List<Path> upstreamClassDirs,
            List<String> notes
    ) {
        var opts = new ArrayList<String>();
        opts.add("-encoding");
        opts.add(unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding());
        opts.add("-Xlint:none");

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
        } else if (unit.sourceCompatibility() != null && !unit.sourceCompatibility().isBlank()) {
            var parsed = parseJavaVersion(unit.sourceCompatibility());
            if (parsed != null && parsed >= 8 && parsed <= HOST_JAVA_FEATURE) {
                var hasAddExports = unit.compilerArgs().stream()
                        .anyMatch(a -> a.startsWith("--add-exports") || a.startsWith("--add-opens"));
                if (!hasAddExports) {
                    opts.add("--release");
                    opts.add(Integer.toString(parsed));
                }
            }
        }

        var cp = new ArrayList<String>();
        if (unitHasModuleInfo) {
            for (var dir : upstreamClassDirs) {
                if (Files.isDirectory(dir)) cp.add(dir.toString());
            }
        }
        for (var p : unit.classpath()) {
            if (Files.exists(p)) {
                cp.add(p.toString());
            }
        }
        if (!cp.isEmpty()) {
            opts.add(unitHasModuleInfo ? "--module-path" : "-classpath");
            opts.add(String.join(File.pathSeparator, cp));
        }

        List<String> ap = new ArrayList<>();
        for (Path p : unit.annotationProcessorPath()) {
            if (Files.exists(p)) {
                ap.add(p.toString());
            }
        }
        if (!ap.isEmpty()) {
            opts.add("-processorpath");
            opts.add(String.join(File.pathSeparator, ap));
            opts.add("-proc:full");
        } else {
            opts.add("-proc:none");
        }

        for (String arg : unit.compilerArgs()) {
            if (!arg.equals("-Werror") && !arg.startsWith("-Xlint")) {
                opts.add(arg);
            }
        }
        return opts;
    }

    private static Integer effectiveRelease(UnitModel unit) {
        if (unit.release() != null) return unit.release();
        var raw = unit.targetCompatibility() != null ? unit.targetCompatibility() : unit.sourceCompatibility();
        return raw != null ? parseJavaVersion(raw) : null;
    }

    private static void parseDeferredModuleInfo(List<SourceEntry> entries, AstExtractor.Collector out) {
        out.hasModuleInfo = true;
        var exportPat = java.util.regex.Pattern.compile("\\b(?:exports|opens)\\s+([a-zA-Z0-9_.]+)");
        var providesPat = java.util.regex.Pattern.compile("\\bprovides\\s+([a-zA-Z0-9_.]+)\\s+with\\s+([^;]+);");
        for (var e : entries) {
            var stripped = e.content().replaceAll("/\\*[\\s\\S]*?\\*/", "").replaceAll("//[^\n]*", "");
            var m = exportPat.matcher(stripped);
            while (m.find()) {
                out.jpmsExportedPackages.add(m.group(1));
            }
            var pm = providesPat.matcher(stripped);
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

    private static List<String> collectErrors(Path rootDir, DiagnosticCollector<JavaFileObject> diagnostics) {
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

    private static boolean hasAnyModuleInfo(List<UnitModel> units, Set<Path> deletedFiles) {
        for (var u : units) {
            for (var dir : u.javaDirs()) {
                var mi = dir.resolve("module-info.java").toAbsolutePath().normalize();
                if (Files.isRegularFile(mi) && !deletedFiles.contains(mi)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Path> collectUpstreamClassDirs(
            UnitModel unit,
            List<UnitModel> allUnits,
            Map<String, Path> unitClassDirs
    ) {
        if (unitClassDirs.isEmpty()) return List.of();
        var byId = BuildModel.indexById(allUnits);
        var needed = new TreeSet<String>();
        var queue = new ArrayList<>(unit.dependencies());
        if (!unit.sourceSet().equals("main")) {
            var mainId = unit.projectPath() + "/main";
            if (byId.containsKey(mainId)) queue.add(mainId);
        }
        while (!queue.isEmpty()) {
            var dep = queue.remove(queue.size() - 1);
            if (!needed.add(dep)) continue;
            var depUnit = byId.get(dep);
            if (depUnit != null) queue.addAll(depUnit.dependencies());
        }
        var dirs = new ArrayList<Path>();
        for (var depId : needed) {
            var d = unitClassDirs.get(depId);
            if (d != null) dirs.add(d);
        }
        return dirs;
    }

    private static Path writeExplodedClasses(Path scratchRoot, String unitId, Map<String, byte[]> bytecode) {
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

    private static void deleteRecursively(Path dir) {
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

    private static Map<String, byte[]> collectUpstreamBytecode(
            UnitModel unit,
            List<UnitModel> allUnits,
            Map<String, Map<String, byte[]>> unitBytecode
    ) {
        // Transitive closure of workspace unit dependencies
        Map<String, UnitModel> byId = BuildModel.indexById(allUnits);
        Set<String> needed = new TreeSet<>();
        List<String> queue = new ArrayList<>(unit.dependencies());
        // A test/secondary source set implicitly sees its own project's main unit
        if (!unit.sourceSet().equals("main")) {
            String mainId = unit.projectPath() + "/main";
            if (byId.containsKey(mainId)) {
                queue.add(mainId);
            }
        }
        while (!queue.isEmpty()) {
            String dep = queue.remove(queue.size() - 1);
            if (!needed.add(dep)) {
                continue;
            }
            UnitModel depUnit = byId.get(dep);
            if (depUnit != null) {
                queue.addAll(depUnit.dependencies());
            }
        }

        Map<String, byte[]> merged = new TreeMap<>();
        for (String depId : needed) {
            Map<String, byte[]> bc = unitBytecode.get(depId);
            if (bc != null) {
                merged.putAll(bc);
            }
        }
        return merged;
    }

    static List<UnitModel> topologicalOrder(List<UnitModel> units) {
        Map<String, UnitModel> byId = BuildModel.indexById(units);
        Map<String, Set<String>> deps = new TreeMap<>();
        for (UnitModel u : units) {
            Set<String> d = new TreeSet<>();
            for (String dep : u.dependencies()) {
                if (byId.containsKey(dep) && !dep.equals(u.unitId())) {
                    d.add(dep);
                }
            }
            if (!u.sourceSet().equals("main")) {
                String ownMain = u.projectPath() + "/main";
                if (byId.containsKey(ownMain) && !ownMain.equals(u.unitId())) {
                    d.add(ownMain);
                }
            }
            deps.put(u.unitId(), d);
        }

        List<UnitModel> result = new ArrayList<>(units.size());
        Set<String> emitted = new TreeSet<>();
        while (result.size() < byId.size()) {
            String ready = null;
            for (String id : byId.keySet()) {
                if (emitted.contains(id)) continue;
                if (emitted.containsAll(deps.get(id))) {
                    ready = id;
                    break;
                }
            }
            if (ready == null) {
                // Break any cycle deterministically by unitId
                for (String id : byId.keySet()) {
                    if (!emitted.contains(id)) {
                        ready = id;
                        break;
                    }
                }
            }
            emitted.add(ready);
            result.add(byId.get(ready));
        }
        return result;
    }

    private record ClasspathTraits(
            boolean hasReflectiveSerializer,
            boolean hasDaggerOrGuice,
            boolean hasSpring,
            boolean hasLombok
    ) {}

    private static ClasspathTraits detectTraits(UnitModel unit) {
        boolean reflective = false;
        boolean daggerOrGuice = false;
        boolean spring = false;
        boolean lombok = false;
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
            if (name.startsWith("spring-context") || name.startsWith("spring-boot")) {
                spring = true;
            }
            if (name.startsWith("lombok-")) {
                lombok = true;
            }
        }
        return new ClasspathTraits(reflective, daggerOrGuice, spring, lombok);
    }

    private static UnitFacts emptyUnitFacts(UnitModel unit) {
        ClasspathTraits t = detectTraits(unit);
        return new UnitFacts(
                unit.unitId(), unit.projectPath(), unit.sourceSet(), unit.isTest(), unit.isLibrary(),
                t.hasReflectiveSerializer(), t.hasDaggerOrGuice(), t.hasSpring(), t.hasLombok(),
                false, Set.of(), Set.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), Set.of(), List.of(), List.of()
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

    private static String readCharContentSafe(JavaFileObject jfo) {
        try {
            CharSequence cs = jfo.getCharContent(true);
            return cs == null ? "" : cs.toString();
        } catch (IOException ignored) {
            return "";
        }
    }
}
