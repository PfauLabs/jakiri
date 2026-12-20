package io.pfaulabs.jakiri;

import io.pfaulabs.deslop.jvm.model.LibraryModels;
import io.pfaulabs.deslop.jvm.toml.TomlParseException;
import io.pfaulabs.deslop.jvm.toml.TomlReader;
import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Strict subset TOML parser for {@code jakiri.toml} (rejects unknown keys and tables).
 */
@UtilityClass
final class TomlParser {
    Configuration parse(String text, String source) {
        try {
            return parseEntries(text, source);
        } catch (TomlParseException e) {
            throw new ToolError(e.getMessage() != null ? e.getMessage() : "invalid TOML in " + source, e);
        }
    }

    private static Configuration parseEntries(String text, String source) {
        String profile = null;
        var ignoreProfiles = List.<String>of();
        var only = List.<String>of();
        var ignore = List.<String>of();
        var exclude = List.<String>of();
        var excludePaths = List.<String>of();
        var ruleEnabled = new TreeMap<String, Boolean>();
        var disableModels = List.<String>of();
        var modelFiles = new ArrayList<String>();
        String metaAnnotations = null;
        var inlineModels = new TreeMap<String, Map<String, List<String>>>();
        var inlineFlags = new TreeMap<String, Boolean>();

        for (var entry : TomlReader.readEntries(text, source)) {
            var table = entry.table();
            var key = entry.key();
            var val = entry.rawValue();
            var line = entry.line();

            if (table.isEmpty()) {
                switch (key) {
                    case "profile" -> profile = TomlReader.parseString(val, source, line);
                    case "ignore_profiles" -> ignoreProfiles = TomlReader.parseStringList(val, source, line);
                    case "only" -> only = TomlReader.parseStringList(val, source, line);
                    case "ignore" -> ignore = TomlReader.parseStringList(val, source, line);
                    case "exclude" -> exclude = TomlReader.parseStringList(val, source, line);
                    case "exclude_paths" -> excludePaths = TomlReader.parseStringList(val, source, line);
                    case "disable_models" -> disableModels = TomlReader.parseStringList(val, source, line);
                    case "meta_annotations" -> metaAnnotations = TomlReader.parseString(val, source, line);
                    default -> throw new ToolError(source + ":" + line + ": unknown config key `" + key + "`");
                }
                continue;
            }

            if (table.startsWith("rules.")) {
                var ruleName = parseRuleName(table, source, line);
                if (!key.equals("enabled")) {
                    throw new ToolError(
                            source + ":" + line + ": unknown key `" + key + "` in [rules." + ruleName + "]");
                }
                ruleEnabled.put(ruleName, TomlReader.parseBool(val, source, line));
                continue;
            }

            if (table.equals("models")) {
                if (key.equals("files")) {
                    modelFiles.addAll(TomlReader.parseStringList(val, source, line));
                } else {
                    throw new ToolError(source + ":" + line + ": unknown key `" + key + "` in [models]");
                }
                continue;
            }

            if (table.startsWith("models.")) {
                var section = table.substring("models.".length()).trim();
                if (!LibraryModels.isKnownModelSection(section)) {
                    throw new ToolError(source + ":" + line + ": unknown model section `[" + table + "]`");
                }
                if (LibraryModels.isKnownBoolKey(section, key)) {
                    inlineFlags.put(section + "." + key, TomlReader.parseBool(val, source, line));
                } else if (LibraryModels.isKnownListKey(section, key)) {
                    var parsed = TomlReader.parseStringList(val, source, line);
                    inlineModels
                            .computeIfAbsent(section, k -> new TreeMap<>())
                            .computeIfAbsent(key, k -> new ArrayList<>())
                            .addAll(parsed);
                } else {
                    throw new ToolError(source + ":" + line + ": unknown key `" + key + "` in `[" + table + "]`");
                }
                continue;
            }

            throw new ToolError(source + ":" + line + ": unknown table `[" + table + "]`");
        }

        return Configuration.builder()
                .profile(profile)
                .ignoreProfiles(ignoreProfiles)
                .only(only)
                .ignore(ignore)
                .exclude(exclude)
                .excludePaths(excludePaths)
                .ruleEnabled(ruleEnabled)
                .disableModels(disableModels)
                .modelFiles(modelFiles)
                .metaAnnotations(metaAnnotations)
                .inlineModels(inlineModels)
                .inlineModelFlags(inlineFlags)
                .build();
    }

    private static String parseRuleName(String header, String source, int lineNum) {
        var ruleName = header.substring("rules.".length()).trim();
        if (ruleName.length() >= 2
                && ((ruleName.startsWith("\"") && ruleName.endsWith("\""))
                        || (ruleName.startsWith("'") && ruleName.endsWith("'")))) {
            ruleName = ruleName.substring(1, ruleName.length() - 1);
        }
        if (ruleName.isEmpty() || ruleName.contains(".")) {
            throw new ToolError(source + ":" + lineNum + ": invalid rule table `[" + header + "]`");
        }
        return ruleName;
    }
}
