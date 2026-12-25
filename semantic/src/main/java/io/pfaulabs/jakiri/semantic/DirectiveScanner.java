package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.Tree;
import io.pfaulabs.jakiri.semantic.Facts.DirectiveFact;
import io.pfaulabs.jakiri.semantic.Facts.DirectiveKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.SuppressAnnotationFact;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Scans raw Java source text for:
 * <ul>
 *   <li>line/column tables (1-based, UTF-16 code units),</li>
 *   <li>suppression directives ({@code // jakiri-ignore[...]: reason} and {@code jakiri-ignore-file}),</li>
 *   <li>non-comment code line count (for {@code long-file}),</li>
 *   <li>generated-file header markers.</li>
 * </ul>
 */
@UtilityClass
final class DirectiveScanner {
    private static final Pattern RULE_TOKEN = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern DIRECTIVE_PREFIX =
            Pattern.compile("^\\s*jakiri-ignore(-file)?(?:\\s*\\[([^]]*)])?(.*)$");

    private static final Pattern TEST_SEAM = Pattern.compile(
            "\\b(?:for|by|in|from)\\s+(?:the\\s+|unit\\s+|integration\\s+|controlled\\s+|our\\s+)*tests?\\b"
                    + "|\\bfor testing\\b|\\btests? (?:only|hook|seam|fixtures?)\\b|\\btest-only\\b",
            Pattern.CASE_INSENSITIVE);

    private record LineSpan(int start, int end) {}

    private sealed interface ParsedRules permits ParsedRules.Ok, ParsedRules.Placeholder, ParsedRules.Invalid {
        record Ok(List<String> rules) implements ParsedRules {}

        record Placeholder() implements ParsedRules {}

        record Invalid(String message) implements ParsedRules {}
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    static final class LineTable {
        private final int[] lineStarts;
        private final int textLength;

        private static LineTable of(String[] lines, int textLength) {
            var starts = new int[lines.length];
            var offset = 0;
            for (var i = 0; i < lines.length; i++) {
                starts[i] = offset;
                offset += lines[i].length() + 1;
            }
            return new LineTable(starts, textLength);
        }

        List<Integer> starts() {
            return Arrays.stream(lineStarts).boxed().toList();
        }

        private int lineCount() {
            return lineStarts.length;
        }

        private int lineOf(int offset) {
            var lo = 0;
            var hi = lineStarts.length - 1;
            while (lo < hi) {
                var mid = (lo + hi + 1) >>> 1;
                if (lineStarts[mid] <= offset) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return lo + 1;
        }

        Pos posOf(String file, int startOffset, int endOffset) {
            var s = Math.max(0, Math.min(startOffset, textLength));
            var e = Math.max(s, Math.min(endOffset, textLength));
            var startLine = lineOf(s);
            var endLine = lineOf(e);
            return new Pos(
                    file,
                    s,
                    e,
                    startLine,
                    (s - lineStarts[startLine - 1]) + 1,
                    endLine,
                    (e - lineStarts[endLine - 1]) + 1);
        }
    }

    record ScanResult(
            LineTable lineTable,
            List<String> lines,
            int codeLines,
            boolean isGenerated,
            List<DirectiveFact> directives) {}

    static ScanResult scan(String relPath, String text) {
        var lines = text.split("\n", -1);
        var table = LineTable.of(lines, text.length());
        var generated = isGeneratedPath(relPath) || hasGeneratedHeader(lines);
        return new SourceLineScanner(relPath, text, lines, table, generated).scan();
    }

    private static boolean isGeneratedPath(String relPath) {
        var lower = relPath.toLowerCase(Locale.ROOT).replace('\\', '/');
        for (var seg : lower.split("/", -1)) {
            if (seg.equals("generated")
                    || seg.equals("__generated__")
                    || seg.equals("generated-sources")
                    || seg.equals("vendor")
                    || seg.equals("third_party")
                    || seg.equals("third-party")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasGeneratedHeader(String[] lines) {
        var limit = Math.min(lines.length, 15);
        for (var i = 0; i < limit; i++) {
            var lower = lines[i].toLowerCase(Locale.ROOT);
            if (lower.contains("@generated")
                    || lower.contains("do not edit")
                    || lower.contains("auto-generated")
                    || lower.contains("generated by ")) {
                return true;
            }
        }
        return false;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class SourceLineScanner {
        private final String relPath;
        private final String text;
        private final String[] lines;
        private final LineTable table;
        private final boolean generated;
        private final List<DirectiveFact> directives = new ArrayList<>();
        private int codeLines;
        private boolean inBlockComment;
        private boolean inTextBlock;

        ScanResult scan() {
            var lineOffset = 0;
            for (var lineIdx = 0; lineIdx < lines.length; lineIdx++) {
                var rawLine = lines[lineIdx];
                var line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
                if (scanLine(line, lineIdx + 1, lineOffset)) {
                    codeLines++;
                }
                lineOffset += rawLine.length() + 1; // +1 for '\n'
            }
            return new ScanResult(table, List.of(lines), codeLines, generated, directives);
        }

        private boolean scanLine(String line, int lineNum, int lineOffset) {
            var inString = false;
            var inChar = false;
            var lineHasCode = false;
            var len = line.length();

            for (var i = 0; i < len; i++) {
                var c = line.charAt(i);
                var next = i + 1 < len ? line.charAt(i + 1) : '\0';

                if (inBlockComment) {
                    if (c == '*' && next == '/') {
                        inBlockComment = false;
                        i++;
                    }
                    continue;
                }
                if (inTextBlock) {
                    lineHasCode = true;
                    if (c == '\\' && i + 1 < len) {
                        i++;
                    } else if (JavaLex.isTripleQuote(line, i, len)) {
                        inTextBlock = false;
                        i += 2;
                    }
                    continue;
                }
                if (inString || inChar) {
                    if (c == '\\' && i + 1 < len) {
                        i++;
                    } else if ((inString && c == '"') || (inChar && c == '\'')) {
                        inString = false;
                        inChar = false;
                    }
                    continue;
                }

                if (c == '/' && next == '/') {
                    recordDirectiveIfPresent(
                            line.substring(i + 2), lineOffset + i, lineOffset + len, lineNum, lineHasCode);
                    break;
                }
                if (c == '/' && next == '*') {
                    var close = line.indexOf("*/", i + 2);
                    if (close >= 0) {
                        recordDirectiveIfPresent(
                                line.substring(i + 2, close),
                                lineOffset + i,
                                lineOffset + close + 2,
                                lineNum,
                                lineHasCode);
                        i = close + 1;
                    } else {
                        recordDirectiveIfPresent(
                                line.substring(i + 2), lineOffset + i, lineOffset + len, lineNum, lineHasCode);
                        inBlockComment = true;
                        break;
                    }
                    continue;
                }
                if (JavaLex.isTripleQuote(line, i, len)) {
                    inTextBlock = true;
                    lineHasCode = true;
                    i += 2;
                } else if (c == '"') {
                    inString = true;
                    lineHasCode = true;
                } else if (c == '\'') {
                    inChar = true;
                    lineHasCode = true;
                } else if (!Character.isWhitespace(c)) {
                    lineHasCode = true;
                }
            }
            return lineHasCode;
        }

        private void recordDirectiveIfPresent(
                String body, int startOff, int endOff, int lineNum, boolean codeBeforeComment) {
            var parsed = tryParseComment(relPath, text, body, startOff, endOff, lineNum, codeBeforeComment, table);
            if (parsed != null) {
                directives.add(parsed);
            }
        }
    }

    private static @Nullable DirectiveFact tryParseComment(
            String relPath,
            String text,
            String body,
            int startOff,
            int endOff,
            int lineNum,
            boolean codeBeforeComment,
            LineTable table) {
        var trimmed = body.stripLeading();
        if (!startsWithDirectiveKeyword(trimmed)) {
            return null;
        }
        var m = DIRECTIVE_PREFIX.matcher(trimmed);
        if (!m.matches()) {
            return null;
        }

        var isFile = m.group(1) != null;
        var bracketed = m.group(2);
        var rest = m.group(3) == null ? "" : m.group(3).trim();
        var pos = table.posOf(relPath, startOff, endOff);
        var kind = isFile ? DirectiveKind.FILE : DirectiveKind.LINE;
        var tag = isFile ? "jakiri-ignore-file" : "jakiri-ignore";

        List<String> rules;
        switch (parseBracketedRules(bracketed, tag)) {
            case ParsedRules.Placeholder ignored -> {
                return null;
            }
            case ParsedRules.Invalid invalid -> {
                return new DirectiveFact(kind, pos, lineNum, lineNum, List.of(), true, invalid.message());
            }
            case ParsedRules.Ok ok -> rules = ok.rules();
        }
        if (rules.isEmpty()) {
            return new DirectiveFact(
                    kind,
                    pos,
                    lineNum,
                    lineNum,
                    List.of(),
                    true,
                    tag + " names no rule and is ignored; write `// " + tag + "[<rule>]: <reason>`");
        }

        var reason = rest.startsWith(":") ? rest.substring(1).trim() : "";
        if (reason.isEmpty()) {
            return new DirectiveFact(
                    kind,
                    pos,
                    lineNum,
                    lineNum,
                    rules,
                    true,
                    tag + "[" + String.join(", ", rules) + "] has no reason and is ignored; write `: <why>` after it");
        }

        var span = resolveCoverageSpan(isFile, codeBeforeComment, text, table, startOff, lineNum);
        return new DirectiveFact(kind, pos, span.start(), span.end(), rules, false, null);
    }

    private static boolean startsWithDirectiveKeyword(String trimmed) {
        if (!trimmed.startsWith("jakiri-ignore")) {
            return false;
        }
        // Ignore prose mentioning jakiri-ignore followed by non-delimiter letters.
        var afterMarker =
                trimmed.startsWith("jakiri-ignore-file") ? "jakiri-ignore-file".length() : "jakiri-ignore".length();
        if (afterMarker < trimmed.length()) {
            var ch = trimmed.charAt(afterMarker);
            return !(Character.isLetterOrDigit(ch) || ch == '-' || ch == '_');
        }
        return true;
    }

    private static ParsedRules parseBracketedRules(@Nullable String bracketed, String tag) {
        if (bracketed == null) {
            return new ParsedRules.Ok(List.of());
        }
        var out = new ArrayList<String>();
        for (var part : bracketed.split(",", -1)) {
            var r = part.trim();
            if (r.isEmpty()) {
                continue;
            }
            if (!RULE_TOKEN.matcher(r).matches()) {
                if (r.startsWith("<") && r.endsWith(">")) {
                    return new ParsedRules.Placeholder();
                }
                return new ParsedRules.Invalid(
                        tag + "[" + bracketed.trim() + "] has invalid rule name `" + r + "` and is ignored");
            }
            out.add(r);
        }
        return new ParsedRules.Ok(out);
    }

    private static LineSpan resolveCoverageSpan(
            boolean isFile, boolean codeBeforeComment, String text, LineTable table, int startOff, int lineNum) {
        if (isFile) {
            return new LineSpan(1, Integer.MAX_VALUE);
        }
        if (codeBeforeComment) {
            return new LineSpan(lineNum, lineNum);
        }
        return computeCoveredLines(text, table, startOff, lineNum);
    }

    private static LineSpan computeCoveredLines(String text, LineTable table, int startOff, int directiveLine) {
        var n = text.length();
        var i = JavaLex.skipSpacesAndComments(text, startOff, n);
        if (i >= n) {
            return new LineSpan(directiveLine, directiveLine);
        }
        var startLine = table.lineOf(i);
        // Walk past stacked annotations (including multi-line arguments) to the declaration line,
        // without skipping past `@interface` annotation type declarations.
        while (i < n && text.charAt(i) == '@' && !JavaLex.isAnnotationInterfaceDecl(text, i, n)) {
            i = JavaLex.skipAnnotationHeader(text, i, n);
            i = JavaLex.skipSpacesAndComments(text, i, n);
        }
        var endLine = i < n ? table.lineOf(i) : table.lineCount();
        return new LineSpan(startLine, Math.max(startLine, endLine));
    }

    /**
     * Finds a reason comment on the line directly above {@code lineNum} or trailing on {@code lineNum}
     * (used for {@code @SuppressWarnings("jakiri:<rule>")}).
     */
    static @Nullable String findAdjacentReason(List<String> lines, int lineNum) {
        if (lineNum < 1 || lineNum > lines.size()) {
            return null;
        }
        var current = lines.get(lineNum - 1);
        var trailing = JavaLex.findLineCommentStart(current);
        if (trailing >= 0) {
            var comment = current.substring(trailing + 2).trim();
            if (!comment.isEmpty() && !comment.startsWith("jakiri-ignore")) {
                return comment;
            }
        }
        if (lineNum >= 2) {
            var above = lines.get(lineNum - 2).trim();
            if (above.startsWith("//")) {
                var comment = above.substring(2).trim();
                if (!comment.isEmpty() && !comment.startsWith("jakiri-ignore")) {
                    return comment;
                }
            }
        }
        return null;
    }

    /** The comment right before the declaration says that the declaration is there for tests. */
    static boolean isDocumentedTestSeam(List<String> lines, Pos declPos) {
        var before = lines.get(declPos.line() - 1).substring(0, declPos.column() - 1);
        if (TEST_SEAM.matcher(before).find()) {
            return true;
        }
        for (var i = declPos.line() - 2; i >= 0; i--) {
            var line = lines.get(i).strip();
            if (!line.startsWith("*") && !line.startsWith("/") && !line.startsWith("@") && !line.endsWith("*/")) {
                return false;
            }
            if (TEST_SEAM.matcher(line).find()) {
                return true;
            }
            if (line.startsWith("/*")) {
                return false;
            }
        }
        return false;
    }

    /** The {@code @SuppressWarnings} written on a declaration, with the reason next to each. */
    static List<SuppressAnnotationFact> suppressWarnings(
            @Nullable ModifiersTree mods, Tree targetTree, SourceLocator locator, List<String> lines) {
        if (mods == null || mods.getAnnotations().isEmpty()) return List.of();
        var found = new ArrayList<SuppressAnnotationFact>();
        Pos covers = null;
        for (var at : mods.getAnnotations()) {
            if (!SymbolKeys.simpleTreeName(at.getAnnotationType()).equals("SuppressWarnings")) continue;
            if (!locator.isExplicitAnnotation(at, "SuppressWarnings")) continue;
            var vals = SymbolKeys.extractAnnotationStringArgs(at);
            if (vals.isEmpty()) continue;
            if (covers == null) covers = locator.treePos(targetTree);
            var aPos = locator.treePos(at);
            var reason = findAdjacentReason(lines, aPos.line());
            if (reason == null) reason = findAdjacentReason(lines, covers.line());
            found.add(new SuppressAnnotationFact(aPos, covers, vals, reason));
        }
        return List.copyOf(found);
    }
}
