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
        fieldInt(sb, "formatVersion", FORMAT_VERSION);
        fieldStr(sb, "jakiriVersion", jakiriVersion);
        fieldStr(sb, "projectPath", module.projectPath());
        fieldStr(sb, "buildDir", module.buildDir().toAbsolutePath().normalize().toString());
        fieldBool(sb, "isLibrary", module.isLibrary());
        fieldBool(sb, "hasSourceGenTaskDeps", false);
        fieldStringList(sb, "mainClasses", module.mainClasses());
        fieldStringList(sb, "manifestClasses", List.of());
        fieldStringList(sb, "projectDependencies", module.projectDependencies());
        fieldStringList(sb, "exposedProjects", module.exposedProjects());
        fieldArtifacts(sb, module.artifacts());
        appendKey(sb, "units");
        sb.append('[');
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
        fieldStr(sb, "sourceSet", u.sourceSet());
        fieldPathList(sb, "javaDirs", u.javaDirs());
        fieldPathList(sb, "generatedDirs", u.generatedDirs());
        fieldPathList(sb, "otherSourceDirs", u.otherSourceDirs());
        fieldPathList(sb, "otherClassesDirs", u.otherClassesDirs());
        fieldPathList(sb, "resourceDirs", u.resourceDirs());
        fieldPathList(sb, "classpath", u.classpath());
        fieldStringList(sb, "directClasspath", List.of());
        fieldPathList(sb, "annotationProcessorPath", u.annotationProcessorPath());
        fieldStringList(sb, "dependencies", u.dependencies());
        fieldProjectVariants(sb, u.projectVariants());
        fieldStringList(sb, "externalArtifacts", u.externalArtifacts());
        var testSelections = u.testSelections();
        fieldStringList(sb, "testSelections", testSelections == null ? List.of() : testSelections);
        fieldNullableInt(sb, "release", u.release());
        fieldNullableStr(sb, "sourceCompatibility", u.sourceCompatibility());
        fieldNullableStr(sb, "targetCompatibility", u.targetCompatibility());
        fieldStr(sb, "encoding", u.encoding());
        fieldStringList(sb, "compilerArgs", u.compilerArgs());
        sb.append('}');
    }

    private static void fieldArtifacts(StringBuilder sb, Map<String, List<Path>> artifacts) {
        appendKey(sb, "artifacts");
        sb.append('{');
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
        appendKey(sb, "projectVariants");
        sb.append('[');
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

    private static void fieldInt(StringBuilder sb, String name, int value) {
        appendKey(sb, name);
        sb.append(value);
    }

    private static void fieldNullableInt(StringBuilder sb, String name, @Nullable Integer value) {
        appendKey(sb, name);
        if (value == null) {
            sb.append("null");
        } else {
            sb.append(value.intValue());
        }
    }

    private static void fieldBool(StringBuilder sb, String name, boolean value) {
        appendKey(sb, name);
        sb.append(value);
    }

    private static void fieldStr(StringBuilder sb, String name, String value) {
        appendKey(sb, name);
        appendJsonString(sb, value);
    }

    private static void fieldNullableStr(StringBuilder sb, String name, @Nullable String value) {
        appendKey(sb, name);
        if (value == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, value);
        }
    }

    private static void fieldStringList(StringBuilder sb, String name, List<String> items) {
        appendKey(sb, name);
        sb.append('[');
        for (var i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, items.get(i));
        }
        sb.append(']');
    }

    private static void fieldPathList(StringBuilder sb, String name, List<Path> items) {
        appendKey(sb, name);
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

    private static void appendKey(StringBuilder sb, String name) {
        if (sb.charAt(sb.length() - 1) != '{') {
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
