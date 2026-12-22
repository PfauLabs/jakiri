package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.JavaFileObject;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Discovers unit Java source files, normalizes BOM/CRLF line endings, and applies in-memory
 * overlays/deletions consistently across both one-shot and incremental session runs.
 */
@UtilityClass
final class UnitSourceLoader {

    record SourceEntry(Path path, String relPath, String content, boolean generated, JavaFileObject fileObject) {}

    /** Normalized in-memory overlay of edited/added and deleted file paths. */
    record Overlay(Map<Path, String> overrides, Set<Path> deleted) {
        static final Overlay EMPTY = new Overlay(Map.of(), Set.of());

        static Overlay of(Map<Path, String> fileOverrides, Set<Path> deletedFiles) {
            var normOverrides = normalizeOverrides(fileOverrides);
            var normDeleted = normalizeDeleted(deletedFiles);
            if (normOverrides.isEmpty() && normDeleted.isEmpty()) {
                return EMPTY;
            }
            return new Overlay(normOverrides, normDeleted);
        }

        boolean isEmpty() {
            return overrides.isEmpty() && deleted.isEmpty();
        }

        Set<Path> diffPaths(Overlay prev) {
            var changed = new TreeSet<Path>();
            for (var e : overrides.entrySet()) {
                if (!e.getValue().equals(prev.overrides.get(e.getKey()))) {
                    changed.add(e.getKey());
                }
            }
            for (var p : prev.overrides.keySet()) {
                if (!overrides.containsKey(p)) {
                    changed.add(p);
                }
            }
            for (var p : deleted) {
                if (!prev.deleted.contains(p)) {
                    changed.add(p);
                }
            }
            for (var p : prev.deleted) {
                if (!deleted.contains(p)) {
                    changed.add(p);
                }
            }
            return changed;
        }
    }

    private enum SourceOrigin {
        NONE,
        MAIN,
        GENERATED
    }

    static List<SourceEntry> applyOverlayToBaseline(
            Path normRootDir, UnitModel unit, List<SourceEntry> base, Overlay overlay) {
        if (overlay.isEmpty()) {
            return base;
        }
        var existingPaths = HashSet.<Path>newHashSet(base.size());
        for (var se : base) {
            existingPaths.add(se.path());
        }
        var extraEntries = findNewOverlayEntries(unit, existingPaths, overlay);
        var anyChanged = !extraEntries.isEmpty()
                || base.stream()
                        .anyMatch(se -> overlay.deleted().contains(se.path())
                                || overlay.overrides().containsKey(se.path()));
        if (!anyChanged) {
            return base;
        }

        var result = new ArrayList<SourceEntry>(base.size() + extraEntries.size());
        for (var se : base) {
            if (overlay.deleted().contains(se.path())) {
                continue;
            }
            var override = overlay.overrides().get(se.path());
            if (override != null) {
                var content = normalizeContent(override);
                var jfo = InMemoryFileManager.inMemorySource(se.path().toUri(), content);
                result.add(new SourceEntry(se.path(), se.relPath(), content, se.generated(), jfo));
            } else {
                result.add(se);
            }
        }
        if (!extraEntries.isEmpty()) {
            for (var e : extraEntries.entrySet()) {
                var raw = overlay.overrides().get(e.getKey());
                if (raw != null) {
                    result.add(buildOverlayEntry(normRootDir, e.getKey(), raw, e.getValue()));
                }
            }
            result.sort(Comparator.comparing(SourceEntry::path));
        }
        return result;
    }

    static List<SourceEntry> collectUnitSources(Path normRootDir, UnitModel unit, Overlay overlay) {
        var charset = Charset.forName(unit.encoding() == null || unit.encoding().isBlank() ? "UTF-8" : unit.encoding());
        var discovered = new TreeMap<Path, Boolean>();
        for (var dir : unit.javaDirs()) {
            collectJavaFiles(dir, false, discovered);
        }
        for (var dir : unit.generatedDirs()) {
            collectJavaFiles(dir, true, discovered);
        }
        if (!overlay.overrides().isEmpty()) {
            discovered.putAll(findNewOverlayEntries(unit, discovered.keySet(), overlay));
        }

        var entries = new ArrayList<SourceEntry>(discovered.size());
        for (var e : discovered.entrySet()) {
            var abs = e.getKey();
            if (overlay.deleted().contains(abs)) {
                continue;
            }
            var override = overlay.overrides().get(abs);
            String rawContent;
            if (override != null) {
                rawContent = override;
            } else {
                try {
                    rawContent = Files.readString(abs, charset);
                } catch (IOException ex) {
                    throw new IllegalStateException("Cannot read source file " + abs + ": " + ex.getMessage(), ex);
                }
            }
            entries.add(buildOverlayEntry(normRootDir, abs, rawContent, e.getValue()));
        }
        return entries;
    }

    static boolean hasAnyModuleInfo(
            List<UnitModel> units, Overlay overlay, @Nullable Map<String, List<SourceEntry>> baselineSources) {
        for (var p : overlay.overrides().keySet()) {
            if (!overlay.deleted().contains(p) && isModuleInfo(p)) {
                return true;
            }
        }
        for (var u : units) {
            if (baselineSources != null) {
                for (var se : baselineSources.getOrDefault(u.unitId(), List.of())) {
                    if (isModuleInfo(se.path()) && !overlay.deleted().contains(se.path())) {
                        return true;
                    }
                }
            } else {
                if (hasModuleInfoInDirs(u.javaDirs(), overlay.deleted())
                        || hasModuleInfoInDirs(u.generatedDirs(), overlay.deleted())) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isModuleInfo(Path path) {
        var name = path.getFileName();
        return name != null && name.toString().equals("module-info.java");
    }

    static String normalizeContent(String content) {
        // Normalize BOM and CRLF -> LF so javac offsets match FixEdits LF offsets identically.
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
            content = content.substring(1);
        }
        if (content.indexOf('\r') >= 0 && content.contains("\r\n")) {
            content = content.replace("\r\n", "\n");
        }
        return content;
    }

    static String relativePath(Path normRootDir, Path abs) {
        var normAbs = abs.toAbsolutePath().normalize();
        if (normAbs.startsWith(normRootDir)) {
            return normRootDir.relativize(normAbs).toString().replace('\\', '/');
        }
        return normAbs.toString().replace('\\', '/');
    }

    private static SourceEntry buildOverlayEntry(Path normRootDir, Path abs, String rawContent, boolean generated) {
        var content = normalizeContent(rawContent);
        var rel = relativePath(normRootDir, abs);
        var jfo = InMemoryFileManager.inMemorySource(abs.toUri(), content);
        return new SourceEntry(abs, rel, content, generated, jfo);
    }

    private static Map<Path, Boolean> findNewOverlayEntries(UnitModel unit, Set<Path> existingPaths, Overlay overlay) {
        var extraEntries = new TreeMap<Path, Boolean>();
        for (var overridePath : overlay.overrides().keySet()) {
            if (overlay.deleted().contains(overridePath)
                    || existingPaths.contains(overridePath)
                    || overridePath.getFileName() == null
                    || !overridePath.getFileName().toString().endsWith(".java")) {
                continue;
            }
            var origin = classifyUnitDir(unit, overridePath);
            if (origin != SourceOrigin.NONE) {
                extraEntries.put(overridePath, origin == SourceOrigin.GENERATED);
            }
        }
        return extraEntries;
    }

    private static SourceOrigin classifyUnitDir(UnitModel unit, Path abs) {
        for (var d : unit.javaDirs()) {
            if (abs.startsWith(d.toAbsolutePath().normalize())) {
                return SourceOrigin.MAIN;
            }
        }
        for (var d : unit.generatedDirs()) {
            if (abs.startsWith(d.toAbsolutePath().normalize())) {
                return SourceOrigin.GENERATED;
            }
        }
        return SourceOrigin.NONE;
    }

    private static boolean hasModuleInfoInDirs(List<Path> dirs, Set<Path> deletedFiles) {
        for (var dir : dirs) {
            var mi = dir.resolve("module-info.java").toAbsolutePath().normalize();
            if (Files.isRegularFile(mi) && !deletedFiles.contains(mi)) {
                return true;
            }
        }
        return false;
    }

    private static void collectJavaFiles(Path dir, boolean generated, Map<Path, Boolean> out) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .forEach(p -> out.putIfAbsent(p.toAbsolutePath().normalize(), generated));
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot walk source directory " + dir + ": " + ex.getMessage(), ex);
        }
    }

    private static Map<Path, String> normalizeOverrides(Map<Path, String> fileOverrides) {
        if (fileOverrides.isEmpty()) {
            return Map.of();
        }
        var out = new TreeMap<Path, String>();
        for (var e : fileOverrides.entrySet()) {
            out.put(e.getKey().toAbsolutePath().normalize(), e.getValue());
        }
        return Collections.unmodifiableMap(out);
    }

    private static Set<Path> normalizeDeleted(Set<Path> deletedFiles) {
        if (deletedFiles.isEmpty()) {
            return Set.of();
        }
        var out = new TreeSet<Path>();
        for (var p : deletedFiles) {
            out.add(p.toAbsolutePath().normalize());
        }
        return Collections.unmodifiableSet(out);
    }

    static boolean isTestPath(String relPath) {
        var p = relPath.replace('\\', '/');
        return p.contains("/src/test/")
                || p.startsWith("src/test/")
                || p.contains("/src/androidTest/")
                || p.startsWith("src/androidTest/")
                || p.contains("/src/integrationTest/")
                || p.startsWith("src/integrationTest/");
    }
}
