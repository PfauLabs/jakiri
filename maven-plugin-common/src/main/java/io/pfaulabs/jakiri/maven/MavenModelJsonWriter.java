package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.maven.MavenPluginModels.ModuleData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.ProjectVariant;
import io.pfaulabs.jakiri.maven.MavenPluginModels.UnitData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Serializes {@link ModuleData} into the formatVersion 2 JSON files consumed by the jakiri engine.
 */
@UtilityClass
final class MavenModelJsonWriter {
    private static final int FORMAT_VERSION = 2;

    static void writeModelDir(Path modelDir, String jakiriVersion, List<ModuleData> modules) throws IOException {
        Files.createDirectories(modelDir);
        for (var module : modules) {
            var outFile = modelDir.resolve(safeFileName(module.projectPath()) + ".json");
            Files.writeString(outFile, renderModuleJson(jakiriVersion, module) + "\n", StandardCharsets.UTF_8);
        }
    }

    static String renderModuleJson(String jakiriVersion, ModuleData module) {
        var sb = new StringBuilder(1024);
        sb.append('{');
        fieldInt(sb, "formatVersion", FORMAT_VERSION, true);
        fieldStr(sb, "jakiriVersion", jakiriVersion, false);
        fieldStr(sb, "projectPath", module.projectPath(), false);
        fieldStr(sb, "buildDir", module.buildDir().toAbsolutePath().normalize().toString(), false);
        fieldBool(sb, "isLibrary", module.isLibrary(), false);
        fieldBool(sb, "hasSourceGenTaskDeps", false, false);
        fieldStringList(sb, "mainClasses", module.mainClasses(), false);
        fieldStringList(sb, "manifestClasses", List.of(), false);
        fieldStringList(sb, "projectDependencies", module.projectDependencies(), false);
        fieldArtifacts(sb, module.artifacts());
        sb.append(",\"units\":[");
        for (var i = 0; i < module.units().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendUnit(sb, module.units().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendUnit(StringBuilder sb, UnitData u) {
        sb.append('{');
        fieldStr(sb, "sourceSet", u.sourceSet(), true);
        fieldPathList(sb, "javaDirs", u.javaDirs(), false);
        fieldPathList(sb, "generatedDirs", u.generatedDirs(), false);
        fieldPathList(sb, "otherSourceDirs", u.otherSourceDirs(), false);
        fieldPathList(sb, "otherClassesDirs", u.otherClassesDirs(), false);
        fieldPathList(sb, "resourceDirs", u.resourceDirs(), false);
        fieldPathList(sb, "classpath", u.classpath(), false);
        fieldStringList(sb, "directClasspath", List.of(), false);
        fieldPathList(sb, "annotationProcessorPath", u.annotationProcessorPath(), false);
        fieldStringList(sb, "dependencies", u.dependencies(), false);
        fieldProjectVariants(sb, u.projectVariants());
        fieldStringList(sb, "externalArtifacts", u.externalArtifacts(), false);
        fieldNullableInt(sb, "release", u.release());
        fieldNullableStr(sb, "sourceCompatibility", u.sourceCompatibility());
        fieldNullableStr(sb, "targetCompatibility", u.targetCompatibility());
        fieldStr(sb, "encoding", u.encoding(), false);
        fieldStringList(sb, "compilerArgs", u.compilerArgs(), false);
        sb.append('}');
    }

    private static void fieldArtifacts(StringBuilder sb, Map<String, List<Path>> artifacts) {
        sb.append(",\"artifacts\":{");
        var first = true;
        for (var entry : new TreeMap<>(artifacts).entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendJsonString(sb, entry.getKey());
            sb.append(':');
            appendPathArray(sb, entry.getValue());
        }
        sb.append('}');
    }

    private static void fieldProjectVariants(StringBuilder sb, List<ProjectVariant> variants) {
        sb.append(",\"projectVariants\":[");
        for (var i = 0; i < variants.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            var pv = variants.get(i);
            sb.append("{\"project\":");
            appendJsonString(sb, pv.projectPath());
            sb.append(",\"variant\":");
            appendJsonString(sb, pv.variant());
            sb.append('}');
        }
        sb.append(']');
    }

    private static void fieldInt(StringBuilder sb, String name, int value, boolean first) {
        appendKey(sb, name, first);
        sb.append(value);
    }

    private static void fieldNullableInt(StringBuilder sb, String name, @Nullable Integer value) {
        appendKey(sb, name, false);
        if (value == null) {
            sb.append("null");
        } else {
            sb.append(value.intValue());
        }
    }

    private static void fieldBool(StringBuilder sb, String name, boolean value, boolean first) {
        appendKey(sb, name, first);
        sb.append(value);
    }

    private static void fieldStr(StringBuilder sb, String name, String value, boolean first) {
        appendKey(sb, name, first);
        appendJsonString(sb, value);
    }

    private static void fieldNullableStr(StringBuilder sb, String name, @Nullable String value) {
        appendKey(sb, name, false);
        if (value == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, value);
        }
    }

    private static void fieldStringList(StringBuilder sb, String name, List<String> items, boolean first) {
        appendKey(sb, name, first);
        sb.append('[');
        for (var i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, items.get(i));
        }
        sb.append(']');
    }

    private static void fieldPathList(StringBuilder sb, String name, List<Path> items, boolean first) {
        appendKey(sb, name, first);
        appendPathArray(sb, items);
    }

    private static void appendPathArray(StringBuilder sb, List<Path> items) {
        sb.append('[');
        for (var i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, items.get(i).toAbsolutePath().normalize().toString());
        }
        sb.append(']');
    }

    private static void appendKey(StringBuilder sb, String name, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, name);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (var i = 0; i < value.length(); i++) {
            var ch = value.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String safeFileName(String projectPath) {
        if (projectPath.equals(":")) {
            return "_root";
        }
        var stripped = projectPath.startsWith(":") ? projectPath.substring(1) : projectPath;
        return stripped.replace("_", "__").replace(":", "_-");
    }
}
