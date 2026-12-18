package io.pfaulabs.jakiri.semantic;

import java.util.Locale;
import lombok.experimental.UtilityClass;

/**
 * Authoritative Java lexical scanning primitives shared by {@link SourceLocator},
 * {@link DirectiveScanner}, {@link MethodBodyAnalyzer}, and {@link CatchAnalyzer}.
 */
@UtilityClass
public final class JavaLex {

    static int skipLineComment(String text, int i, int n) {
        while (i < n && text.charAt(i) != '\n') {
            i++;
        }
        return i < n ? i + 1 : n;
    }

    static int skipBlockComment(String text, int i, int n) {
        while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
            i++;
        }
        return Math.min(n, i + 2);
    }

    static boolean isTripleQuote(String text, int i, int n) {
        return i + 2 < n && text.charAt(i) == '"' && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"';
    }

    public static int skipQuotedLiteral(String text, int i, int n) {
        var quote = text.charAt(i);
        if (quote == '"' && isTripleQuote(text, i, n)) {
            return skipTextBlock(text, i + 3, n);
        }
        i++;
        while (i < n) {
            var c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else {
                i++;
                if (c == quote) {
                    return i;
                }
            }
        }
        return n;
    }

    private static int skipTextBlock(String text, int i, int n) {
        while (i < n) {
            var c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (isTripleQuote(text, i, n)) {
                // Consume unescaped trailing '"' immediately before the closing '"""' (e.g. '""""').
                while (i + 3 < n && text.charAt(i + 3) == '"') {
                    i++;
                }
                return i + 3;
            } else {
                i++;
            }
        }
        return n;
    }

    static int skipSpacesAndComments(String text, int i, int n) {
        while (i < n) {
            var c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                i = skipLineComment(text, i + 2, n);
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                i = skipBlockComment(text, i + 2, n);
            } else {
                break;
            }
        }
        return i;
    }

    static boolean isAnnotationInterfaceDecl(String text, int atIndex, int n) {
        var nameStart = skipSpacesAndComments(text, atIndex + 1, n);
        if (!text.startsWith("interface", nameStart)) {
            return false;
        }
        var after = nameStart + "interface".length();
        return after >= n || !Character.isJavaIdentifierPart(text.charAt(after));
    }

    static int skipAnnotationHeader(String text, int i, int n) {
        i = skipSpacesAndComments(text, i + 1, n);
        while (i < n && (Character.isJavaIdentifierPart(text.charAt(i)) || text.charAt(i) == '.')) {
            i++;
        }
        var nextNonWs = skipSpacesAndComments(text, i, n);
        if (nextNonWs < n && text.charAt(nextNonWs) == '(') {
            var depth = 1;
            i = nextNonWs + 1;
            while (i < n && depth > 0) {
                var ch = text.charAt(i);
                var next = i + 1 < n ? text.charAt(i + 1) : '\0';
                if (ch == '/' && next == '/') {
                    i = skipLineComment(text, i + 2, n);
                } else if (ch == '/' && next == '*') {
                    i = skipBlockComment(text, i + 2, n);
                } else if (ch == '"' || ch == '\'') {
                    i = skipQuotedLiteral(text, i, n);
                } else if (ch == '(') {
                    depth++;
                    i++;
                } else if (ch == ')') {
                    depth--;
                    i++;
                } else {
                    i++;
                }
            }
        }
        return i;
    }

    static int findLineCommentStart(String line) {
        var n = line.length();
        var i = 0;
        while (i < n) {
            var c = line.charAt(i);
            var next = i + 1 < n ? line.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                return i;
            } else if (c == '/' && next == '*') {
                i = skipBlockComment(line, i + 2, n);
            } else if (c == '"' || c == '\'') {
                i = skipQuotedLiteral(line, i, n);
            } else {
                i++;
            }
        }
        return -1;
    }

    static boolean containsTodoMarker(String text) {
        var len = text.length();
        var i = 0;
        while (i < len) {
            var c = text.charAt(i);
            var next = i + 1 < len ? text.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                var end = skipLineComment(text, i + 2, len);
                if (hasTodoKeyword(text.substring(i + 2, end))) {
                    return true;
                }
                i = end;
            } else if (c == '/' && next == '*') {
                var end = skipBlockComment(text, i + 2, len);
                if (hasTodoKeyword(text.substring(i + 2, end))) {
                    return true;
                }
                i = end;
            } else if (c == '"') {
                var end = skipQuotedLiteral(text, i, len);
                if (hasTodoKeyword(text.substring(i, end))) {
                    return true;
                }
                i = end;
            } else if (c == '\'') {
                i = skipQuotedLiteral(text, i, len);
            } else {
                i++;
            }
        }
        return false;
    }

    static boolean hasTodoKeyword(String text) {
        var upper = text.toUpperCase(Locale.ROOT);
        return upper.contains("TODO")
                || upper.contains("FIXME")
                || upper.contains("XXX")
                || upper.contains("NOT IMPLEMENTED")
                || upper.contains("NOT YET IMPLEMENTED")
                || upper.contains("PLACEHOLDER");
    }
}
