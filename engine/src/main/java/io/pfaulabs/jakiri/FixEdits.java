package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/**
 * Source text edit primitives for {@code jakiri fix}, preserving CRLF line endings and UTF-8 BOM,
 * cleaning blank lines around whole-line deletions, and detecting files emptied of all code.
 */
@UtilityClass
final class FixEdits {
    private record DeletionSeam(int offset, boolean directlyAfterOpenBrace, boolean directlyBeforeCloseBrace) {}

    private record ImportLine(int start, int end, String simpleName) {}

    private static final Pattern SINGLE_IMPORT_PATTERN = Pattern.compile(
            "^\\s*import\\s+(?:static\\s+)?([A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+)\\s*;\\s*$"
    );


    record Span(String relPath, int start, int end, String replacement) {
        boolean isDelete() {
            return replacement.isEmpty();
        }
    }

    record SourceFile(Path absPath, String lfText, boolean hasBom, boolean hasCrlf, boolean hasCode, Charset charset) {
        static SourceFile read(Path projectRoot, String relPath, Charset charset) throws IOException {
            var cs = charset != null ? charset : StandardCharsets.UTF_8;
            Path abs = projectRoot.resolve(relPath).toAbsolutePath().normalize();
            String raw = Files.readString(abs, cs);
            boolean bom = !raw.isEmpty() && raw.charAt(0) == '\uFEFF';
            String noBom = bom ? raw.substring(1) : raw;
            boolean crlf = noBom.contains("\r\n");
            String lf = crlf ? noBom.replace("\r\n", "\n") : noBom;
            return new SourceFile(abs, lf, bom, crlf, hasCodeDeclarations(lf), cs);
        }

        String restoreFormatting(String editedLf) {
            String body = hasCrlf ? editedLf.replace("\n", "\r\n") : editedLf;
            return hasBom ? "\uFEFF" + body : body;
        }
    }

    record DraftResult(
            Map<Path, String> overrides,
            Set<Path> deletedFiles,
            Map<Path, SourceFile> touchedOriginals
    ) {}

    static SourceFile loadCached(Path projectRoot, Map<String, SourceFile> cache, String rel) throws IOException {
        return loadCached(projectRoot, cache, rel, StandardCharsets.UTF_8);
    }

    static SourceFile loadCached(
            Path projectRoot,
            Map<String, SourceFile> cache,
            String rel,
            Charset charset
    ) throws IOException {
        SourceFile sf = cache.get(rel);
        if (sf == null) {
            sf = SourceFile.read(projectRoot, rel, charset);
            cache.put(rel, sf);
        }
        return sf;
    }

    private static int lineStart(String text, int pos) {
        return text.lastIndexOf('\n', pos - 1) + 1;
    }

    private static int lineEnd(String text, int pos) {
        int nl = text.indexOf('\n', pos);
        return nl >= 0 ? nl : text.length();
    }

    /**
     * Expands a declaration or statement span to cover leading indentation, attached Javadoc/comments
     * (excluding {@code // region}, {@code // endregion}, {@code // <editor-fold}, {@code // jakiri-ignore-file}),
     * and the trailing newline.
     */
    static Span expandDeclarationDelete(String relPath, String lfText, Pos pos, boolean includeLeadingComments) {
        int start = Math.clamp(pos.startOffset(), 0, lfText.length());
        int end = Math.clamp(pos.endOffset(), start, lfText.length());

        int ls = lineStart(lfText, start);
        boolean wholeLine = lfText.substring(ls, start).isBlank();
        if (wholeLine) {
            start = ls;
        }

        int le = lineEnd(lfText, end);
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
        int start = Math.clamp(pos.startOffset(), 0, lfText.length());
        int end = Math.clamp(pos.endOffset(), start, lfText.length());

        int ls = lineStart(lfText, start);
        int le = lineEnd(lfText, end);

        if (lfText.substring(ls, start).isBlank() && lfText.substring(end, le).isBlank()) {
            int delEnd = le < lfText.length() ? le + 1 : le;
            return new Span(relPath, ls, delEnd, "");
        }
        // Trailing comment on a code line: also strip horizontal spaces immediately before `//`
        int trimStart = start;
        while (trimStart > ls && (lfText.charAt(trimStart - 1) == ' ' || lfText.charAt(trimStart - 1) == '\t')) {
            trimStart--;
        }
        return new Span(relPath, trimStart, end, "");
    }

    static Span stripAnnotation(String relPath, String lfText, Pos annotationPos) {
        int start = Math.clamp(annotationPos.startOffset(), 0, lfText.length());
        int end = Math.clamp(annotationPos.endOffset(), start, lfText.length());
        // If annotation sits alone on its own line, delete the whole line; else delete annotation + trailing space
        int ls = lineStart(lfText, start);
        int le = lineEnd(lfText, end);
        if (lfText.substring(ls, start).isBlank() && lfText.substring(end, le).isBlank()) {
            int delEnd = le < lfText.length() ? le + 1 : le;
            return new Span(relPath, ls, delEnd, "");
        }
        int after = end;
        while (after < le && (lfText.charAt(after) == ' ' || lfText.charAt(after) == '\t')) {
            after++;
        }
        return new Span(relPath, start, after, "");
    }

    /**
     * Finds the {@code public} modifier keyword in the header of a declaration (skipping annotations,
     * comments, and string literals) and replaces it with {@code ""} (package-private) or {@code "private "}.
     */
    static Span narrowVisibility(String relPath, String lfText, Pos declPos, String targetVisibility) {
        var start = Math.clamp(declPos.startOffset(), 0, lfText.length());
        var end = Math.clamp(declPos.endOffset(), start, lfText.length());
        var i = start;
        var parenDepth = 0;
        while (i < end) {
            var c = lfText.charAt(i);
            if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '/') {
                while (i < end && lfText.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '*') {
                var close = lfText.indexOf("*/", i + 2);
                i = close >= 0 ? Math.min(end, close + 2) : end;
            } else if (c == '"') {
                if (i + 2 < end && lfText.charAt(i + 1) == '"' && lfText.charAt(i + 2) == '"') {
                    i = skipTextBlock(lfText, i + 3, end);
                } else {
                    i = skipQuotedLiteral(lfText, i + 1, end, '"');
                }
            } else if (c == '\'') {
                i = skipQuotedLiteral(lfText, i + 1, end, '\'');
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
            String targetVisibility
    ) {
        var afterWord = kwStart + "public".length();
        if (!targetVisibility.isEmpty()) {
            return new Span(relPath, kwStart, afterWord, targetVisibility);
        }
        var delEnd = afterWord;
        while (delEnd < end && (lfText.charAt(delEnd) == ' ' || lfText.charAt(delEnd) == '\t')) {
            delEnd++;
        }
        return new Span(relPath, kwStart, delEnd, "");
    }

    private static int extendBackOverComments(String text, int declLineStart) {
        int cur = declLineStart;
        while (cur > 0) {
            int prevEnd = cur - 1; // points to '\n'
            int prevStart = lineStart(text, prevEnd);
            String line = text.substring(prevStart, prevEnd).trim();
            if (line.startsWith("//")) {
                if (isPreservedLineComment(line)) {
                    break;
                }
                cur = prevStart;
                continue;
            }
            if (line.endsWith("*/")) {
                int blockStart = findBlockCommentStart(text, prevEnd);
                if (blockStart >= 0) {
                    int blockLineStart = lineStart(text, blockStart);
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
        int closePos = text.lastIndexOf("*/", prevEnd - 2);
        if (closePos < 0 || !text.substring(closePos + 2, prevEnd).isBlank()) {
            return -1;
        }
        int targetEnd = closePos + 2;
        int i = 0;
        while (i < targetEnd) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < targetEnd && text.charAt(i + 1) == '/') {
                int nl = text.indexOf('\n', i + 2);
                i = nl >= 0 ? nl + 1 : targetEnd;
            } else if (c == '/' && i + 1 < targetEnd && text.charAt(i + 1) == '*') {
                int close = text.indexOf("*/", i + 2);
                if (close < 0) {
                    return -1;
                }
                int commentEnd = close + 2;
                if (commentEnd == targetEnd) {
                    return i;
                }
                i = commentEnd;
            } else if (c == '"') {
                if (i + 2 < targetEnd && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                    i = skipTextBlock(text, i + 3, targetEnd);
                } else {
                    i = skipQuotedLiteral(text, i + 1, targetEnd, '"');
                }
            } else if (c == '\'') {
                i = skipQuotedLiteral(text, i + 1, targetEnd, '\'');
            } else {
                i++;
            }
        }
        return -1;
    }

    private static boolean isPreservedLineComment(String trimmed) {
        String body = trimmed.substring(2).trim().toLowerCase(java.util.Locale.ROOT);
        return body.startsWith("region")
                || body.startsWith("endregion")
                || body.startsWith("<editor-fold")
                || body.startsWith("</editor-fold")
                || body.startsWith("jakiri-ignore-file");
    }

    private static boolean isPreservedBlockComment(String text, int blockStart, int prevEnd) {
        return text.substring(blockStart, prevEnd)
                .toLowerCase(java.util.Locale.ROOT)
                .contains("jakiri-ignore-file");
    }

    static DraftResult applyEdits(
            Path projectRoot,
            Map<String, SourceFile> fileCache,
            List<Span> spans
    ) throws IOException {
        Map<String, List<Span>> byFile = new TreeMap<>();
        for (Span s : spans) {
            byFile.computeIfAbsent(s.relPath(), k -> new ArrayList<>()).add(s);
        }

        Map<Path, String> overrides = new TreeMap<>();
        Set<Path> deleted = new TreeSet<>();
        Map<Path, SourceFile> originals = new TreeMap<>();

        for (Map.Entry<String, List<Span>> e : byFile.entrySet()) {
            String rel = e.getKey();
            SourceFile sf = loadCached(projectRoot, fileCache, rel);
            originals.put(sf.absPath(), sf);

            List<Span> merged = mergeSpans(e.getValue());
            String orig = sf.lfText();
            StringBuilder sb = new StringBuilder(orig.length());
            List<DeletionSeam> seams = new ArrayList<>();
            int cursor = 0;
            for (Span s : merged) {
                int st = Math.clamp(s.start(), cursor, orig.length());
                int en = Math.clamp(s.end(), st, orig.length());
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
            String edited = sb.toString();

            if (sf.hasCode() && !hasCodeDeclarations(edited)) {
                deleted.add(sf.absPath());
            } else {
                overrides.put(sf.absPath(), pruneNewlyUnusedImports(orig, edited));
            }
        }
        return new DraftResult(overrides, deleted, originals);
    }

    private static List<Span> mergeSpans(List<Span> raw) {
        List<Span> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingInt(Span::start).thenComparingInt(Span::end));
        List<Span> out = new ArrayList<>();
        for (Span s : sorted) {
            if (out.isEmpty()) {
                out.add(s);
                continue;
            }
            Span prev = out.get(out.size() - 1);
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
        int i = pos - 2;
        while (i >= 0 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i--;
        }
        return i >= 0 && text.charAt(i) == '{';
    }

    private static boolean lineAtStartsWithCloseBrace(CharSequence text, int pos) {
        int i = pos;
        int len = text.length();
        while (i < len && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i < len && text.charAt(i) == '}';
    }

    private static void tidyDeletionSeams(StringBuilder sb, List<DeletionSeam> seams) {
        for (int idx = seams.size() - 1; idx >= 0; idx--) {
            var seam = seams.get(idx);
            int pos = Math.min(seam.offset(), sb.length());
            int blankStart = findBlankRunStart(sb, pos);
            int blankEnd = findBlankRunEnd(sb, pos);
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
        int cur = pos;
        while (cur > 0 && text.charAt(cur - 1) == '\n') {
            int ls = cur - 1;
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
        int cur = pos;
        int len = text.length();
        while (cur < len) {
            int nl = cur;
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
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
        }
        return true;
    }

    private static int countNewlines(CharSequence text, int start, int end) {
        int count = 0;
        for (int i = start; i < end; i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    static boolean hasCodeDeclarations(String lfText) {
        String stripped = stripCommentsAndStrings(lfText);
        int len = stripped.length();
        int lineStart = 0;
        while (lineStart <= len) {
            int nl = stripped.indexOf('\n', lineStart);
            int lineEnd = nl >= 0 ? nl : len;
            String t = stripped.substring(lineStart, lineEnd).trim();
            if (!t.isEmpty() && !t.startsWith("package ") && !t.startsWith("import ")) {
                return true;
            }
            if (nl < 0) break;
            lineStart = nl + 1;
        }
        return false;
    }

    private static String stripCommentsAndStrings(String text) {
        int n = text.length();
        var sb = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                sb.append(' ');
                i += 2;
                while (i < n) {
                    char bc = text.charAt(i);
                    if (bc == '*' && i + 1 < n && text.charAt(i + 1) == '/') {
                        i += 2;
                        break;
                    }
                    if (bc == '\n') {
                        sb.append('\n');
                    }
                    i++;
                }
            } else if (c == '"') {
                if (i + 2 < n && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                    sb.append("\"\"\"\"\"\"");
                    i = skipTextBlock(text, i + 3, n);
                } else {
                    sb.append("\"\"");
                    i = skipQuotedLiteral(text, i + 1, n, '"');
                }
            } else if (c == '\'') {
                sb.append("''");
                i = skipQuotedLiteral(text, i + 1, n, '\'');
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /**
     * Removes single-type and single-static import lines whose imported simple name was referenced
     * in {@code orig} outside import statements and is no longer referenced anywhere in {@code edited}
     * (preserving wildcard imports, Javadoc references, and pre-existing unused imports).
     */
    static String pruneNewlyUnusedImports(String orig, String edited) {
        if (!edited.contains("import ")) {
            return edited;
        }
        var imports = findSingleImportLines(edited);
        if (imports.isEmpty()) {
            return edited;
        }
        var usedAfter = collectNonImportIdentifiers(edited);
        var maybeOrphaned = new ArrayList<ImportLine>();
        for (var imp : imports) {
            if (!usedAfter.contains(imp.simpleName())) {
                maybeOrphaned.add(imp);
            }
        }
        if (maybeOrphaned.isEmpty()) {
            return edited;
        }
        var usedBefore = collectNonImportIdentifiers(orig);
        var toDelete = new ArrayList<ImportLine>();
        for (var imp : maybeOrphaned) {
            if (usedBefore.contains(imp.simpleName())) {
                toDelete.add(imp);
            }
        }
        if (toDelete.isEmpty()) {
            return edited;
        }
        var sb = new StringBuilder(edited.length());
        var seams = new ArrayList<DeletionSeam>(toDelete.size());
        var cursor = 0;
        for (var imp : toDelete) {
            sb.append(edited, cursor, imp.start());
            seams.add(new DeletionSeam(sb.length(), false, false));
            cursor = imp.end();
        }
        sb.append(edited, cursor, edited.length());
        tidyDeletionSeams(sb, seams);
        return sb.toString();
    }

    private static List<ImportLine> findSingleImportLines(String text) {
        var out = new ArrayList<ImportLine>();
        var len = text.length();
        var i = 0;
        var inBlockComment = false;
        while (i < len) {
            var nl = text.indexOf('\n', i);
            var end = nl >= 0 ? nl : len;
            var delEnd = nl >= 0 ? nl + 1 : len;
            var line = text.substring(i, end);
            if (!inBlockComment) {
                var trimmed = line.trim();
                if (trimmed.startsWith("/*")) {
                    if (!trimmed.contains("*/")) {
                        inBlockComment = true;
                    }
                } else if (trimmed.startsWith("import ")) {
                    var m = SINGLE_IMPORT_PATTERN.matcher(line);
                    if (m.matches()) {
                        var fq = m.group(1);
                        var dot = fq.lastIndexOf('.');
                        out.add(new ImportLine(i, delEnd, fq.substring(dot + 1)));
                    }
                } else if (startsTypeBody(trimmed)) {
                    break;
                }
            } else if (line.contains("*/")) {
                inBlockComment = false;
            }
            i = delEnd;
        }
        return out;
    }

    private static boolean startsTypeBody(String trimmed) {
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("package ")
                || trimmed.startsWith("@") || trimmed.startsWith("import ")) {
            return false;
        }
        return trimmed.contains("{");
    }

    private static Set<String> collectNonImportIdentifiers(String text) {
        var idents = new HashSet<String>();
        var len = text.length();
        var i = 0;
        var atLineStart = true;
        while (i < len) {
            var c = text.charAt(i);
            if (c == '\n') {
                atLineStart = true;
                i++;
                continue;
            }
            if (c == ' ' || c == '\t' || c == '\r') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len && text.charAt(i + 1) == '/') {
                var nl = text.indexOf('\n', i + 2);
                i = nl >= 0 ? nl : len;
                continue;
            }
            if (c == '/' && i + 1 < len && text.charAt(i + 1) == '*') {
                var isJavadoc = i + 2 < len && text.charAt(i + 2) == '*' && !(i + 3 < len && text.charAt(i + 3) == '/');
                var close = text.indexOf("*/", i + 2);
                var end = close >= 0 ? close + 2 : len;
                if (isJavadoc) {
                    collectIdentifiersInSlice(text, i + 3, close >= 0 ? close : len, idents);
                }
                i = end;
                continue;
            }
            if (c == '"') {
                atLineStart = false;
                if (i + 2 < len && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                    i = skipTextBlock(text, i + 3, len);
                } else {
                    i = skipQuotedLiteral(text, i + 1, len, '"');
                }
                continue;
            }
            if (c == '\'') {
                atLineStart = false;
                i = skipQuotedLiteral(text, i + 1, len, '\'');
                continue;
            }
            if (atLineStart && (startsKeyword(text, i, "import") || startsKeyword(text, i, "package"))) {
                var semi = text.indexOf(';', i);
                i = semi >= 0 ? semi + 1 : len;
                atLineStart = false;
                continue;
            }
            atLineStart = false;
            if (Character.isJavaIdentifierStart(c)) {
                var start = i++;
                while (i < len && Character.isJavaIdentifierPart(text.charAt(i))) {
                    i++;
                }
                idents.add(text.substring(start, i));
                continue;
            }
            i++;
        }
        return idents;
    }

    private static boolean startsKeyword(String text, int pos, String keyword) {
        var end = pos + keyword.length();
        return text.startsWith(keyword, pos)
                && end < text.length()
                && !Character.isJavaIdentifierPart(text.charAt(end));
    }

    private static void collectIdentifiersInSlice(String text, int start, int end, Set<String> out) {
        var i = start;
        while (i < end) {
            if (Character.isJavaIdentifierStart(text.charAt(i))) {
                var s = i++;
                while (i < end && Character.isJavaIdentifierPart(text.charAt(i))) {
                    i++;
                }
                out.add(text.substring(s, i));
            } else {
                i++;
            }
        }
    }
}
