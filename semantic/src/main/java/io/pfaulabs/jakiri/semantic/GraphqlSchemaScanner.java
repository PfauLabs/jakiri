package io.pfaulabs.jakiri.semantic;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Dependency-free GraphQL SDL scanner for {@code *.graphql}, {@code *.graphqls}, and {@code *.gql}
 * resource files. Extracts {@code type}, {@code interface}, and {@code input} field names so
 * {@code graphql-java} / Netflix DGS / Spring for GraphQL reflective property accessors stay live.
 */
@UtilityClass
final class GraphqlSchemaScanner {
    private static final Set<String> TYPE_KEYWORDS = Set.of("type", "interface", "input");
    private static final Set<String> TOP_LEVEL_KEYWORDS = Set.of(
            "type", "interface", "input", "enum", "union", "scalar", "schema", "directive", "extend"
    );

    static void scan(String content, Map<String, Set<String>> out) {
        var clean = stripCommentsAndStrings(content);
        int len = clean.length();
        int i = 0;
        while (i < len) {
            i = skipWs(clean, i);
            if (i >= len) {
                break;
            }
            if (isIdentStart(clean.charAt(i))) {
                int start = i;
                i = readIdentEnd(clean, i);
                var word = clean.substring(start, i);
                if (word.equals("extend")) {
                    continue;
                }
                if (TYPE_KEYWORDS.contains(word)) {
                    i = parseTypeBlock(clean, i, out);
                }
            } else if (clean.charAt(i) == '{') {
                i = skipBalanced(clean, i, '{', '}');
            } else {
                i++;
            }
        }
    }

    private static int parseTypeBlock(String s, int pos, Map<String, Set<String>> out) {
        int len = s.length();
        int i = skipWs(s, pos);
        if (i >= len || !isIdentStart(s.charAt(i))) {
            return i;
        }
        int nameStart = i;
        i = readIdentEnd(s, i);
        var typeName = s.substring(nameStart, i);

        // Advance past `implements ...` and `@directive(...)` until `{` (or abort on another top-level decl).
        int parenDepth = 0;
        while (i < len) {
            char c = s.charAt(i);
            if (c == '(') {
                parenDepth++;
                i++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
            } else if (parenDepth == 0 && c == '{') {
                return parseFields(s, i + 1, typeName, out);
            } else if (parenDepth == 0 && (c == '}' || c == '=')) {
                return i;
            } else if (parenDepth == 0 && c == '@') {
                i = readIdentEnd(s, i + 1);
            } else if (parenDepth == 0 && isIdentStart(c)) {
                var wordStart = i;
                var wordEnd = readIdentEnd(s, i);
                if (TOP_LEVEL_KEYWORDS.contains(s.substring(wordStart, wordEnd))) {
                    return wordStart;
                }
                i = wordEnd;
            } else {
                i++;
            }
        }
        return i;
    }

    private static int parseFields(String s, int pos, String typeName, Map<String, Set<String>> out) {
        int len = s.length();
        int i = pos;
        int braceDepth = 1;
        int parenDepth = 0;
        while (i < len && braceDepth > 0) {
            char c = s.charAt(i);
            if (c == '{') {
                braceDepth++;
                i++;
            } else if (c == '}') {
                braceDepth--;
                i++;
            } else if (c == '(') {
                parenDepth++;
                i++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
            } else if (braceDepth == 1 && parenDepth == 0 && c == '@') {
                // Skip directive name (`@deprecated`, etc.); any `(...)` args are handled by parenDepth.
                i = readIdentEnd(s, i + 1);
            } else if (braceDepth == 1 && parenDepth == 0 && isIdentStart(c)) {
                int start = i;
                i = readIdentEnd(s, i);
                int next = skipWs(s, i);
                if (next < len && (s.charAt(next) == ':' || s.charAt(next) == '(')) {
                    out.computeIfAbsent(typeName, k -> new TreeSet<>()).add(s.substring(start, i));
                }
            } else {
                i++;
            }
        }
        return i;
    }

    private static String stripCommentsAndStrings(String s) {
        int len = s.length();
        var sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = s.charAt(i);
            if (c == '#') {
                while (i < len && s.charAt(i) != '\n') {
                    sb.append(' ');
                    i++;
                }
            } else if (c == '"' && i + 2 < len && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
                sb.append("   ");
                i += 3;
                while (i < len) {
                    if (s.charAt(i) == '\\' && i + 3 < len && s.startsWith("\"\"\"", i + 1)) {
                        sb.append("    ");
                        i += 4;
                    } else if (i + 2 < len && s.startsWith("\"\"\"", i)) {
                        sb.append("   ");
                        i += 3;
                        break;
                    } else {
                        sb.append(s.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
            } else if (c == '"') {
                sb.append(' ');
                i++;
                while (i < len && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\' && i + 1 < len) {
                        sb.append("  ");
                        i += 2;
                    } else if (s.charAt(i) == '"') {
                        sb.append(' ');
                        i++;
                        break;
                    } else {
                        sb.append(' ');
                        i++;
                    }
                }
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static int skipBalanced(String s, int pos, char open, char close) {
        int len = s.length();
        int depth = 0;
        int i = pos;
        while (i < len) {
            char c = s.charAt(i++);
            if (c == open) {
                depth++;
            } else if (c == close && --depth == 0) {
                return i;
            }
        }
        return i;
    }

    private static int skipWs(String s, int i) {
        int len = s.length();
        while (i < len && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',')) {
            i++;
        }
        return i;
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
    }

    private static int readIdentEnd(String s, int i) {
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (isIdentStart(c) || (c >= '0' && c <= '9')) {
                i++;
            } else {
                break;
            }
        }
        return i;
    }
}
