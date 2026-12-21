package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.Overlay;
import io.pfaulabs.jakiri.semantic.UnitSourceLoader.SourceEntry;
import io.pfaulabs.jakiri.semantic.hash.Sha256Writer;
import java.io.IOException;
import java.lang.module.ModuleDescriptor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Manages the temporary exploded-class directory needed for javac's {@code --module-path} when any
 * unit in a batch contains a {@code module-info.java}, cleaning it up on {@link #close()}.
 */
record JpmsScratch(Path rootDir) implements AutoCloseable {
    record UpstreamClassDir(String unitId, Path dir) {}

    private static final Pattern MODULE_NAME_PAT = Pattern.compile("\\b(?:open\\s+)?module\\s+([a-zA-Z0-9_.]+)");
    private static final Pattern DEFERRED_EXPORT_PAT = Pattern.compile("\\b(?:exports|opens)\\s+([a-zA-Z0-9_.]+)");
    private static final Pattern DEFERRED_PROVIDES_PAT =
            Pattern.compile("\\bprovides\\s+([a-zA-Z0-9_.]+)\\s+with\\s+([^;]+);");

    static @Nullable JpmsScratch createIfNeeded(
            List<UnitModel> units, Overlay overlay, @Nullable Map<String, List<SourceEntry>> baselineSources) {
        if (!UnitSourceLoader.hasAnyModuleInfo(units, overlay, baselineSources)) {
            return null;
        }
        try {
            return new JpmsScratch(
                    Files.createTempDirectory("jakiri-jpms-").toAbsolutePath().normalize());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create JPMS scratch directory: " + e.getMessage(), e);
        }
    }

    Path writeExplodedClasses(String unitId, Map<String, byte[]> bytecode) {
        var dirName = safeDirName(unitId);
        var outDir = rootDir.resolve(dirName);
        try {
            Files.createDirectories(outDir);
            for (var e : bytecode.entrySet()) {
                var target = outDir.resolve(e.getKey().replace('.', '/') + ".class");
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.write(target, e.getValue());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write JPMS class cache for " + unitId + ": " + e.getMessage(), e);
        }
        return outDir;
    }

    @Override
    public void close() {
        try (var walk = Files.walk(rootDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort temp cleanup
                }
            });
        } catch (IOException ignored) {
            // best-effort temp cleanup
        }
    }

    static @Nullable String extractModuleName(List<SourceEntry> moduleInfos) {
        for (var e : moduleInfos) {
            var stripped = e.content().replaceAll("/\\*[\\s\\S]*?\\*/", "").replaceAll("//[^\n]*", "");
            var m = MODULE_NAME_PAT.matcher(stripped);
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    static @Nullable String readCompiledModuleName(Path classDir) {
        var mi = classDir.resolve("module-info.class");
        if (!Files.isRegularFile(mi)) {
            return null;
        }
        try (var in = Files.newInputStream(mi)) {
            return ModuleDescriptor.read(in).name();
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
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
                for (var impl : pm.group(2).split(",", -1)) {
                    var t = impl.trim();
                    if (!t.isEmpty()) {
                        out.jpmsServiceProviders.add(t);
                    }
                }
            }
        }
    }

    private static String safeDirName(String unitId) {
        var hash = new Sha256Writer();
        hash.writeString(unitId);
        var prefix = hash.hexDigest().substring(0, 12);
        var readable = unitId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return prefix + "_" + readable;
    }
}
