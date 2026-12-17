package io.pfaulabs.jakiri.core;

import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Dependency-free strict subset TOML reader shared by {@code jakiri.toml} and library model files.
 * Supports top-level keys, {@code [table]} / {@code [section.subsection]} headers, strings
 * (single/double quoted), booleans, and single- or multi-line string arrays.
 */
@UtilityClass
public final class TomlReader {
    public record Entry(String table, String key, String rawValue, int line) {}

    public static List<Entry> readEntries(String text, String source) {
        var entries = new ArrayList<Entry>();
        var rawLines = text.split("\n", -1);
        var currentTable = "";
        var i = 0;
        while (i < rawLines.length) {
            var lineNum = i + 1;
            var line = stripComment(rawLines[i]).trim();
            i++;
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("[")) {
                currentTable = parseTableHeader(line, source, lineNum);
                continue;
            }
            var eq = line.indexOf('=');
            if (eq <= 0) {
                throw new ToolError(source + ":" + lineNum + ": expected `key = value`, got `" + line + "`");
            }
            var key = line.substring(0, eq).trim();
            var valBuf = new StringBuilder(line.substring(eq + 1).trim());
            if (valBuf.toString().startsWith("[") && !hasClosingBracket(valBuf.toString())) {
                while (i < rawLines.length) {
                    var cont = stripComment(rawLines[i]).trim();
                    i++;
                    if (!cont.isEmpty()) {
                        valBuf.append(' ').append(cont);
                    }
                    if (hasClosingBracket(valBuf.toString())) {
                        break;
                    }
                }
            }
            entries.add(new Entry(currentTable, key, valBuf.toString().trim(), lineNum));
        }
        return entries;
    }

    public static boolean parseBool(String val, String source, int line) {
        if ("true".equals(val)) return true;
        if ("false".equals(val)) return false;
        throw new ToolError(source + ":" + line + ": expected boolean, got `" + val + "`");
    }

    public static String parseString(String val, String source, int line) {
        if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) {
            return unescape(val.substring(1, val.length() - 1));
        }
        if (val.length() >= 2 && val.startsWith("'") && val.endsWith("'")) {
            return val.substring(1, val.length() - 1);
        }
        throw new ToolError(source + ":" + line + ": expected string, got `" + val + "`");
    }

    public static List<String> parseStringList(String val, String source, int line) {
        if (!val.startsWith("[") || !val.endsWith("]")) {
            throw new ToolError(source + ":" + line + ": expected array of strings, got `" + val + "`");
        }
        var inner = val.substring(1, val.length() - 1).trim();
        if (inner.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<String>();
        var idx = 0;
        var n = inner.length();
        while (idx < n) {
            while (idx < n && (Character.isWhitespace(inner.charAt(idx)) || inner.charAt(idx) == ',')) {
                idx++;
            }
            if (idx >= n) {
                break;
            }
            var q = inner.charAt(idx);
            if (q != '"' && q != '\'') {
                throw new ToolError(source + ":" + line + ": expected quoted string in array, got `" + inner.substring(idx) + "`");
            }
            var sb = new StringBuilder();
            idx++;
            var closed = false;
            while (idx < n) {
                var c = inner.charAt(idx++);
                if (q == '"' && c == '\\' && idx < n) {
                    sb.append(unescapeChar(inner.charAt(idx++)));
                } else if (c == q) {
                    closed = true;
                    break;
                } else {
                    sb.append(c);
                }
            }
            if (!closed) {
                throw new ToolError(source + ":" + line + ": unterminated string in array");
            }
            out.add(sb.toString());
            while (idx < n && Character.isWhitespace(inner.charAt(idx))) {
                idx++;
            }
            if (idx < n && inner.charAt(idx) != ',') {
                throw new ToolError(source + ":" + line + ": expected `,` between array items");
            }
        }
        return out;
    }

    private static String parseTableHeader(String line, String source, int lineNum) {
        if (!line.endsWith("]") || line.startsWith("[[")) {
            throw new ToolError(source + ":" + lineNum + ": malformed TOML table header `" + line + "`");
        }
        var header = line.substring(1, line.length() - 1).trim();
        if (header.isEmpty()) {
            throw new ToolError(source + ":" + lineNum + ": empty TOML table header");
        }
        return header;
    }

    private static String stripComment(String line) {
        var inDouble = false;
        var inSingle = false;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (inDouble) {
                if (c == '\\' && i + 1 < line.length()) i++;
                else if (c == '"') inDouble = false;
            } else if (inSingle) {
                if (c == '\'') inSingle = false;
            } else if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '#') {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static boolean hasClosingBracket(String s) {
        var inDouble = false;
        var inSingle = false;
        var depth = 0;
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (inDouble) {
                if (c == '\\') i++;
                else if (c == '"') inDouble = false;
            } else if (inSingle) {
                if (c == '\'') inSingle = false;
            } else if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) return true;
            }
        }
        return false;
    }

    private static String unescape(String s) {
        var sb = new StringBuilder(s.length());
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                sb.append(unescapeChar(s.charAt(++i)));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static char unescapeChar(char c) {
        return switch (c) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '\\' -> '\\';
            case '"' -> '"';
            default -> c;
        };
    }
}
