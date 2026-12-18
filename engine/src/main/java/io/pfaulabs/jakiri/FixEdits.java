package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Source text edit primitives for {@code jakiri fix}, preserving CRLF line endings and UTF-8 BOM,
 * cleaning blank lines around whole-line deletions, and detecting files emptied of all code.
 */
@UtilityClass
final class FixEdits {
    record DeletionSeam(int offset, boolean directlyAfterOpenBrace, boolean directlyBeforeCloseBrace) {}

    record Span(String relPath, int start, int end, String replacement) {
        boolean isDelete() {
            return replacement.isEmpty();
        }
    }

    record SourceFile(Path absPath, String lfText, boolean hasBom, boolean hasCrlf, boolean hasCode, Charset charset) {
        static SourceFile read(Path projectRoot, String relPath, Charset charset) throws IOException {
            var cs = charset != null ? charset : StandardCharsets.UTF_8;
            var abs = projectRoot.resolve(relPath).toAbsolutePath().normalize();
            var raw = Files.readString(abs, cs);
            var bom = !raw.isEmpty() && raw.charAt(0) == '\uFEFF';
            var noBom = bom ? raw.substring(1) : raw;
            var crlf = noBom.contains("\r\n");
            var lf = crlf ? noBom.replace("\r\n", "\n") : noBom;
            return new SourceFile(abs, lf, bom, crlf, hasCodeDeclarations(lf), cs);
        }

        String restoreFormatting(String editedLf) {
            var body = hasCrlf ? editedLf.replace("\n", "\r\n") : editedLf;
            return hasBom ? "\uFEFF" + body : body;
        }
    }

    /** Caches loaded source files together with their unit-resolved charsets. */
    @RequiredArgsConstructor
    static final class SourceCache {
        private final Path projectRoot;
        private final Map<String, Charset> fileCharsets;
        private final Map<String, SourceFile> cache = new TreeMap<>();

        SourceFile load(String relPath) throws IOException {
            var sf = cache.get(relPath);
            if (sf == null) {
                var cs = fileCharsets.getOrDefault(relPath, StandardCharsets.UTF_8);
                sf = SourceFile.read(projectRoot, relPath, cs);
                cache.put(relPath, sf);
            }
            return sf;
        }
    }

    record DraftResult(
            Map<Path, String> overrides,
            Set<Path> deletedFiles,
            Map<Path, SourceFile> touchedOriginals
    ) {}

    private static int lineStart(String text, int pos) {
        return text.lastIndexOf('\n', pos - 1) + 1;
    }

    private static int lineEnd(String text, int pos) {
        var nl = text.indexOf('\n', pos);
        return nl >= 0 ? nl : text.length();
    }

    /**
     * Expands a declaration or statement span to cover leading indentation, attached Javadoc/comments
     * (excluding {@code // region}, {@code // endregion}, {@code // <editor-fold}, {@code // jakiri-ignore-file}),
     * and the trailing newline.
     */
    static Span expandDeclarationDelete(String relPath, String lfText, Pos pos, boolean includeLeadingComments) {
        var start = Math.clamp(pos.startOffset(), 0, lfText.length());
        var end = Math.clamp(pos.endOffset(), start, lfText.length());

        var ls = lineStart(lfText, start);
        var wholeLine = lfText.substring(ls, start).isBlank();
        if (wholeLine) {
            start = ls;
        }

        var le = lineEnd(lfText, end);
        if (wholeLine && lfText.substring(end, le).isBlank()) {
            end = le < lfText.length() ? le + 1 : le;
        } else {
            wholeLine = false;
        }

        if (wholeLine && includeLeadingComments) {
            start = extendBackOverComments(lfText, start);
        }
        return new Span(relPath, start, end, "");
    }

    static Span deleteCommentDirective(String relPath, String lfText, Pos pos) {
        var start = Math.clamp(pos.startOffset(), 0, lfText.length());
        var end = Math.clamp(pos.endOffset(), start, lfText.length());

        var ls = lineStart(lfText, start);
        var le = lineEnd(lfText, end);

        if (lfText.substring(ls, start).isBlank() && lfText.substring(end, le).isBlank()) {
            var delEnd = le < lfText.length() ? le + 1 : le;
            return new Span(relPath, ls, delEnd, "");
        }
        // Trailing comment on a code line: also strip horizontal spaces immediately before `//`
        var trimStart = start;
        while (trimStart > ls && (lfText.charAt(trimStart - 1) == ' ' || lfText.charAt(trimStart - 1) == '\t')) {
            trimStart--;
        }
        return new Span(relPath, trimStart, end, "");
    }

    static Span stripAnnotation(String relPath, String lfText, Pos annotationPos) {
        var start = Math.clamp(annotationPos.startOffset(), 0, lfText.length());
        var end = Math.clamp(annotationPos.endOffset(), start, lfText.length());
        var ls = lineStart(lfText, start);
        var le = lineEnd(lfText, end);
        if (lfText.substring(ls, start).isBlank() && lfText.substring(end, le).isBlank()) {
            var delEnd = le < lfText.length() ? le + 1 : le;
            return new Span(relPath, ls, delEnd, "");
        }
        var after = end;
        while (after < le && (lfText.charAt(after) == ' ' || lfText.charAt(after) == '\t')) {
            after++;
        }
        return new Span(relPath, start, after, "");
    }

    /**
     * Finds the {@code public} modifier keyword in the header of a declaration (skipping annotations,
     * comments, and string literals) and narrows it to {@link Visibility#PACKAGE} or {@link Visibility#PRIVATE}.
     */
    static Span narrowVisibility(String relPath, String lfText, Pos declPos, Visibility targetVisibility) {
        var start = Math.clamp(declPos.startOffset(), 0, lfText.length());
        var end = Math.clamp(declPos.endOffset(), start, lfText.length());
        var i = start;
        var parenDepth = 0;
        while (i < end) {
            var c = lfText.charAt(i);
            if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '/') {
                var nl = lfText.indexOf('\n', i + 2);
                i = nl >= 0 ? Math.min(end, nl) : end;
            } else if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '*') {
                var close = lfText.indexOf("*/", i + 2);
                i = close >= 0 ? Math.min(end, close + 2) : end;
            } else if (c == '"' || c == '\'') {
                i = skipStringOrChar(lfText, i, end);
            } else if (c == '(') {
                parenDepth++;
                i++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
            } else if (parenDepth == 0 && (c == '{' || c == ';')) {
                break;
            } else if (parenDepth == 0 && c == 'p' && isPublicKeywordAt(lfText, start, end, i)) {
                return buildVisibilityReplacement(relPath, lfText, i, end, targetVisibility);
            } else {
                i++;
            }
        }
        return null;
    }

    static int skipStringOrChar(String text, int quotePos, int end) {
        var quote = text.charAt(quotePos);
        if (quote == '"' && quotePos + 2 < end
                && text.charAt(quotePos + 1) == '"' && text.charAt(quotePos + 2) == '"') {
            return skipTextBlock(text, quotePos + 3, end);
        }
        return skipQuotedLiteral(text, quotePos + 1, end, quote);
    }

    private static int skipQuotedLiteral(String text, int i, int end, char quote) {
        while (i < end) {
            var c = text.charAt(i);
            if (c == '\\') {
                i = Math.min(end, i + 2);
            } else {
                i++;
                if (c == quote) {
                    return i;
                }
            }
        }
        return end;
    }

    private static int skipTextBlock(String text, int i, int end) {
        while (i < end) {
            var c = text.charAt(i);
            if (c == '\\') {
                i = Math.min(end, i + 2);
            } else if (c == '"' && i + 2 < end && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                while (i + 3 < end && text.charAt(i + 3) == '"') {
                    i++;
                }
                return i + 3;
            } else {
                i++;
            }
        }
        return end;
    }

    private static boolean isPublicKeywordAt(String text, int start, int end, int i) {
        if (!text.startsWith("public", i)) {
            return false;
        }
        var prevOk = i == start || !Character.isJavaIdentifierPart(text.charAt(i - 1));
        var afterWord = i + "public".length();
        return prevOk && afterWord < end && !Character.isJavaIdentifierPart(text.charAt(afterWord));
    }

    private static Span buildVisibilityReplacement(
            String relPath,
            String lfText,
            int kwStart,
            int end,
            Visibility targetVisibility
    ) {
        var afterWord = kwStart + "public".length();
        if (targetVisibility == Visibility.PRIVATE) {
            return new Span(relPath, kwStart, afterWord, "private");
        }
        var delEnd = afterWord;
        while (delEnd < end && (lfText.charAt(delEnd) == ' ' || lfText.charAt(delEnd) == '\t')) {
            delEnd++;
        }
        return new Span(relPath, kwStart, delEnd, "");
    }

    private static int extendBackOverComments(String text, int declLineStart) {
        var cur = declLineStart;
        while (cur > 0) {
            var prevEnd = cur - 1; // points to '\n'
            var prevStart = lineStart(text, prevEnd);
            var line = text.substring(prevStart, prevEnd).trim();
            if (line.startsWith("//")) {
                if (isPreservedLineComment(line)) {
                    break;
                }
                cur = prevStart;
                continue;
            }
            if (line.endsWith("*/")) {
                var blockStart = findBlockCommentStart(text, prevEnd);
                if (blockStart >= 0) {
                    var blockLineStart = lineStart(text, blockStart);
                    if (text.substring(blockLineStart, blockStart).isBlank()) {
                        if (isPreservedBlockComment(text, blockStart, prevEnd)) {
                            break;
                        }
                        cur = blockLineStart;
                        continue;
                    }
                }
            }
            break;
        }
        return cur;
    }

    private static int findBlockCommentStart(String text, int prevEnd) {
        var closePos = text.lastIndexOf("*/", prevEnd - 2);
        if (closePos < 0 || !text.substring(closePos + 2, prevEnd).isBlank()) {
            return -1;
        }
        var targetEnd = closePos + 2;
        var i = 0;
        while (i < targetEnd) {
            var c = text.charAt(i);
            if (c == '/' && i + 1 < targetEnd && text.charAt(i + 1) == '/') {
                var nl = text.indexOf('\n', i + 2);
                i = nl >= 0 ? nl + 1 : targetEnd;
            } else if (c == '/' && i + 1 < targetEnd && text.charAt(i + 1) == '*') {
                var close = text.indexOf("*/", i + 2);
                if (close < 0) {
                    return -1;
                }
                var commentEnd = close + 2;
                if (commentEnd == targetEnd) {
                    return i;
                }
                i = commentEnd;
            } else if (c == '"' || c == '\'') {
                i = skipStringOrChar(text, i, targetEnd);
            } else {
                i++;
            }
        }
        return -1;
    }

    private static boolean isPreservedLineComment(String trimmed) {
        var body = trimmed.substring(2).trim().toLowerCase(Locale.ROOT);
        return body.startsWith("region")
                || body.startsWith("endregion")
                || body.startsWith("<editor-fold")
                || body.startsWith("</editor-fold")
                || body.startsWith("jakiri-ignore-file");
    }

    private static boolean isPreservedBlockComment(String text, int blockStart, int prevEnd) {
        return text.substring(blockStart, prevEnd)
                .toLowerCase(Locale.ROOT)
                .contains("jakiri-ignore-file");
    }

    static DraftResult applyEdits(SourceCache sourceCache, List<Span> spans) throws IOException {
        var byFile = new TreeMap<String, List<Span>>();
        for (var s : spans) {
            byFile.computeIfAbsent(s.relPath(), k -> new ArrayList<>()).add(s);
        }

        var overrides = new TreeMap<Path, String>();
        var deleted = new TreeSet<Path>();
        var originals = new TreeMap<Path, SourceFile>();

        for (var e : byFile.entrySet()) {
            var sf = sourceCache.load(e.getKey());
            originals.put(sf.absPath(), sf);

            var merged = mergeSpans(e.getValue());
            var orig = sf.lfText();
            var sb = new StringBuilder(orig.length());
            var seams = new ArrayList<DeletionSeam>();
            var cursor = 0;
            for (var s : merged) {
                var st = Math.clamp(s.start(), cursor, orig.length());
                var en = Math.clamp(s.end(), st, orig.length());
                sb.append(orig, cursor, st);
                if (s.isDelete() && en > st && isWholeLineDeletion(orig, st, en)) {
                    seams.add(new DeletionSeam(
                            sb.length(),
                            lineBeforeEndsWithOpenBrace(orig, st),
                            lineAtStartsWithCloseBrace(orig, en)
                    ));
                }
                sb.append(s.replacement());
                cursor = en;
            }
            sb.append(orig, cursor, orig.length());
            tidyDeletionSeams(sb, seams);
            var edited = sb.toString();

            if (sf.hasCode() && !hasCodeDeclarations(edited)) {
                deleted.add(sf.absPath());
            } else {
                overrides.put(sf.absPath(), ImportPruner.pruneNewlyUnusedImports(orig, edited));
            }
        }
        return new DraftResult(overrides, deleted, originals);
    }

    private static List<Span> mergeSpans(List<Span> raw) {
        var sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingInt(Span::start).thenComparingInt(Span::end));
        var out = new ArrayList<Span>();
        for (var s : sorted) {
            if (out.isEmpty()) {
                out.add(s);
                continue;
            }
            var prev = out.getLast();
            if (s.start() <= prev.end() && prev.isDelete() && s.isDelete()) {
                out.set(out.size() - 1, new Span(
                        prev.relPath(), prev.start(), Math.max(prev.end(), s.end()), ""
                ));
            } else if (s.start() >= prev.end()) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean isWholeLineDeletion(String text, int start, int end) {
        return (start == 0 || text.charAt(start - 1) == '\n')
                && (end == text.length() || text.charAt(end - 1) == '\n');
    }

    private static boolean lineBeforeEndsWithOpenBrace(CharSequence text, int pos) {
        if (pos <= 0 || text.charAt(pos - 1) != '\n') {
            return false;
        }
        var i = pos - 2;
        while (i >= 0 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i--;
        }
        return i >= 0 && text.charAt(i) == '{';
    }

    private static boolean lineAtStartsWithCloseBrace(CharSequence text, int pos) {
        var i = pos;
        var len = text.length();
        while (i < len && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i < len && text.charAt(i) == '}';
    }

    static void tidyDeletionSeams(StringBuilder sb, List<DeletionSeam> seams) {
        for (var idx = seams.size() - 1; idx >= 0; idx--) {
            var seam = seams.get(idx);
            var pos = Math.min(seam.offset(), sb.length());
            var blankStart = findBlankRunStart(sb, pos);
            var blankEnd = findBlankRunEnd(sb, pos);
            if (blankStart >= blankEnd) {
                continue;
            }
            if ((seam.directlyAfterOpenBrace() && lineBeforeEndsWithOpenBrace(sb, blankStart))
                    || (seam.directlyBeforeCloseBrace() && lineAtStartsWithCloseBrace(sb, blankEnd))) {
                sb.delete(blankStart, blankEnd);
            } else if (countNewlines(sb, blankStart, blankEnd) > 1) {
                sb.replace(blankStart, blankEnd, "\n");
            }
        }
    }

    private static int findBlankRunStart(CharSequence text, int pos) {
        var cur = pos;
        while (cur > 0 && text.charAt(cur - 1) == '\n') {
            var ls = cur - 1;
            while (ls > 0 && text.charAt(ls - 1) != '\n') {
                ls--;
            }
            if (!isHorizontalWhitespace(text, ls, cur - 1)) {
                break;
            }
            cur = ls;
        }
        return cur;
    }

    private static int findBlankRunEnd(CharSequence text, int pos) {
        var cur = pos;
        var len = text.length();
        while (cur < len) {
            var nl = cur;
            while (nl < len && text.charAt(nl) != '\n') {
                nl++;
            }
            if (nl >= len || !isHorizontalWhitespace(text, cur, nl)) {
                break;
            }
            cur = nl + 1;
        }
        return cur;
    }

    private static boolean isHorizontalWhitespace(CharSequence text, int start, int end) {
        for (var i = start; i < end; i++) {
            var c = text.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
        }
        return true;
    }

    private static int countNewlines(CharSequence text, int start, int end) {
        var count = 0;
        for (var i = start; i < end; i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    static boolean hasCodeDeclarations(String lfText) {
        var stripped = stripCommentsAndStrings(lfText);
        var len = stripped.length();
        var lineStart = 0;
        while (lineStart <= len) {
            var nl = stripped.indexOf('\n', lineStart);
            var lineEnd = nl >= 0 ? nl : len;
            var t = stripped.substring(lineStart, lineEnd).trim();
            if (!t.isEmpty() && !t.startsWith("package ") && !t.startsWith("import ")) {
                return true;
            }
            if (nl < 0) {
                break;
            }
            lineStart = nl + 1;
        }
        return false;
    }

    private static String stripCommentsAndStrings(String text) {
        var n = text.length();
        var sb = new StringBuilder(n);
        var i = 0;
        while (i < n) {
            var c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                var nl = text.indexOf('\n', i + 2);
                i = nl >= 0 ? nl : n;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                sb.append(' ');
                i += 2;
                while (i < n) {
                    var bc = text.charAt(i);
                    if (bc == '*' && i + 1 < n && text.charAt(i + 1) == '/') {
                        i += 2;
                        break;
                    }
                    if (bc == '\n') {
                        sb.append('\n');
                    }
                    i++;
                }
            } else if (c == '"' || c == '\'') {
                sb.append(c == '\'' ? "''" : "\"\"");
                i = skipStringOrChar(text, i, n);
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }
}
