package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.ToolError;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Strict subset TOML parser for {@code jakiri.toml} (rejects unknown keys and tables).
 */
@UtilityClass
final class TomlParser {
    Configuration parse(String text, String source) {
        String profile = null;
        var ignoreProfiles = List.<String>of();
        var only = List.<String>of();
        var ignore = List.<String>of();
        var exclude = List.<String>of();
        var excludePaths = List.<String>of();
        var ruleEnabled = new TreeMap<String, Boolean>();

        var rawLines = text.split("\n", -1);
        String currentRuleTable = null;
        var i = 0;
        while (i < rawLines.length) {
            var line = stripComment(rawLines[i]).trim();
            i++;
            if (line.isEmpty()) continue;

            if (line.startsWith("[")) {
                currentRuleTable = parseRuleTableHeader(line, source, i);
                continue;
            }

            var eq = line.indexOf('=');
            if (eq <= 0) {
                throw new ToolError(source + ":" + i + ": expected `key = value`, got `" + line + "`");
            }
            var key = line.substring(0, eq).trim();
            var valBuf = new StringBuilder(line.substring(eq + 1).trim());

            if (valBuf.toString().startsWith("[") && !hasClosingBracket(valBuf.toString())) {
                while (i < rawLines.length) {
                    var cont = stripComment(rawLines[i]).trim();
                    i++;
                    if (!cont.isEmpty()) valBuf.append(' ').append(cont);
                    if (hasClosingBracket(valBuf.toString())) break;
                }
            }
            var val = valBuf.toString().trim();

            if (currentRuleTable != null) {
                if (!"enabled".equals(key)) {
                    throw new ToolError(source + ":" + i + ": unknown key `" + key + "` in [rules." + currentRuleTable + "]");
                }
                ruleEnabled.put(currentRuleTable, parseBool(val, source, i));
                continue;
            }

            switch (key) {
                case "profile" -> profile = parseString(val, source, i);
                case "ignore_profiles" -> ignoreProfiles = parseStringList(val, source, i);
                case "only" -> only = parseStringList(val, source, i);
                case "ignore" -> ignore = parseStringList(val, source, i);
                case "exclude" -> exclude = parseStringList(val, source, i);
                case "exclude_paths" -> excludePaths = parseStringList(val, source, i);
                default -> throw new ToolError(source + ":" + i + ": unknown config key `" + key + "`");
            }
        }

        return new Configuration(profile, ignoreProfiles, only, ignore, exclude, excludePaths, ruleEnabled);
    }

    private static String parseRuleTableHeader(String line, String source, int lineNum) {
        if (!line.endsWith("]")) {
            throw new ToolError(source + ":" + lineNum + ": malformed TOML table header `" + line + "`");
        }
        var header = line.substring(1, line.length() - 1).trim();
        if (!header.startsWith("rules.")) {
            throw new ToolError(source + ":" + lineNum + ": unknown table `[" + header + "]`");
        }
        var ruleName = header.substring("rules.".length()).trim();
        if (ruleName.startsWith("\"") && ruleName.endsWith("\"") && ruleName.length() >= 2) {
            ruleName = ruleName.substring(1, ruleName.length() - 1);
        }
        if (ruleName.isEmpty() || ruleName.contains(".")) {
            throw new ToolError(source + ":" + lineNum + ": invalid rule table `[" + header + "]`");
        }
        return ruleName;
    }

    private static String stripComment(String line) {
        var inStr = false;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (inStr) {
                if (c == '\\' && i + 1 < line.length()) i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') {
                inStr = true;
            } else if (c == '#') {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static boolean hasClosingBracket(String s) {
        var inStr = false;
        var depth = 0;
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') {
                inStr = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) return true;
            }
        }
        return false;
    }

    private static boolean parseBool(String val, String source, int line) {
        if ("true".equals(val)) return true;
        if ("false".equals(val)) return false;
        throw new ToolError(source + ":" + line + ": expected boolean, got `" + val + "`");
    }

    private static String parseString(String val, String source, int line) {
        if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) {
            return unescape(val.substring(1, val.length() - 1));
        }
        if (val.length() >= 2 && val.startsWith("'") && val.endsWith("'")) {
            return val.substring(1, val.length() - 1);
        }
        throw new ToolError(source + ":" + line + ": expected string, got `" + val + "`");
    }

    private static List<String> parseStringList(String val, String source, int line) {
        if (!val.startsWith("[") || !val.endsWith("]")) {
            throw new ToolError(source + ":" + line + ": expected array of strings, got `" + val + "`");
        }
        var inner = val.substring(1, val.length() - 1).trim();
        if (inner.isEmpty()) return List.of();
        var items = new ArrayList<String>();
        var idx = 0;
        while (idx < inner.length()) {
            while (idx < inner.length() && (Character.isWhitespace(inner.charAt(idx)) || inner.charAt(idx) == ',')) {
                idx++;
            }
            if (idx >= inner.length()) break;
            var q = inner.charAt(idx);
            if (q != '"' && q != '\'') {
                throw new ToolError(source + ":" + line + ": expected string element in array");
            }
            var end = idx + 1;
            while (end < inner.length()) {
                var c = inner.charAt(end);
                if (q == '"' && c == '\\') {
                    end += 2;
                    continue;
                }
                if (c == q) break;
                end++;
            }
            if (end >= inner.length()) {
                throw new ToolError(source + ":" + line + ": unterminated string in array");
            }
            var raw = inner.substring(idx + 1, end);
            items.add(q == '"' ? unescape(raw) : raw);
            idx = end + 1;
        }
        return items;
    }

    private static String unescape(String s) {
        var sb = new StringBuilder(s.length());
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                var n = s.charAt(++i);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
