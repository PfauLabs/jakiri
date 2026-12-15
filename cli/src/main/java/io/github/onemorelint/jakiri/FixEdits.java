package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Source text edit primitives for {@code jakiri fix}, preserving CRLF line endings and UTF-8 BOM,
 * cleaning blank lines around whole-line deletions, and detecting files emptied of all code.
 */
final class FixEdits {
    private FixEdits() {}

    record Span(String relPath, int start, int end, String replacement, boolean wholeLineDelete)
            implements Comparable<Span> {
        @Override
        public int compareTo(Span o) {
            int c = relPath.compareTo(o.relPath);
            if (c != 0) return c;
            c = Integer.compare(start, o.start);
            return c != 0 ? c : Integer.compare(end, o.end);
        }

        boolean isDelete() {
            return replacement.isEmpty();
        }
    }

    record SourceFile(Path absPath, String relPath, String lfText, boolean hasBom, boolean hasCrlf) {
        static SourceFile read(Path projectRoot, String relPath) throws IOException {
            Path abs = projectRoot.resolve(relPath).toAbsolutePath().normalize();
            String raw = Files.readString(abs, StandardCharsets.UTF_8);
            boolean bom = !raw.isEmpty() && raw.charAt(0) == '\uFEFF';
            String noBom = bom ? raw.substring(1) : raw;
            boolean crlf = noBom.contains("\r\n");
            String lf = crlf ? noBom.replace("\r\n", "\n") : noBom;
            return new SourceFile(abs, relPath, lf, bom, crlf);
        }

        String restoreFormatting(String editedLf) {
            String body = hasCrlf ? editedLf.replace("\n", "\r\n") : editedLf;
            return hasBom ? "\uFEFF" + body : body;
        }
    }

    record DraftResult(
            Map<Path, String> overrides,
            Set<Path> deletedFiles,
            Map<String, SourceFile> touchedOriginals
    ) {}

    /**
     * Expands a declaration or statement span to cover leading indentation, attached Javadoc/comments
     * (excluding {@code // region}, {@code // endregion}, {@code // <editor-fold}, {@code // jakiri-ignore-file}),
     * and the trailing newline.
     */
    static Span expandDeclarationDelete(String relPath, String lfText, Pos pos, boolean includeLeadingComments) {
        int start = Math.max(0, Math.min(pos.startOffset(), lfText.length()));
        int end = Math.max(start, Math.min(pos.endOffset(), lfText.length()));

        // Walk back to start of line if only whitespace precedes `start`
        int lineStart = start;
        while (lineStart > 0 && lfText.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        String prefix = lfText.substring(lineStart, start);
        boolean wholeLine = prefix.isBlank();
        if (wholeLine) {
            start = lineStart;
        }

        // Walk forward to end of line if only whitespace/trailing comment follows `end`
        int lineEnd = end;
        while (lineEnd < lfText.length() && lfText.charAt(lineEnd) != '\n') {
            lineEnd++;
        }
        String suffix = lfText.substring(end, lineEnd);
        if (wholeLine && suffix.isBlank()) {
            end = lineEnd < lfText.length() ? lineEnd + 1 : lineEnd;
        } else {
            wholeLine = false;
        }

        if (wholeLine && includeLeadingComments) {
            start = extendBackOverComments(lfText, start);
        }
        return new Span(relPath, start, end, "", wholeLine);
    }

    static Span deleteCommentDirective(String relPath, String lfText, Pos pos) {
        int start = Math.max(0, Math.min(pos.startOffset(), lfText.length()));
        int end = Math.max(start, Math.min(pos.endOffset(), lfText.length()));

        int lineStart = start;
        while (lineStart > 0 && lfText.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        int lineEnd = end;
        while (lineEnd < lfText.length() && lfText.charAt(lineEnd) != '\n') {
            lineEnd++;
        }

        boolean onlyOnLine = lfText.substring(lineStart, start).isBlank()
                && lfText.substring(end, lineEnd).isBlank();
        if (onlyOnLine) {
            int delEnd = lineEnd < lfText.length() ? lineEnd + 1 : lineEnd;
            return new Span(relPath, lineStart, delEnd, "", true);
        }
        // Trailing comment on a code line: also strip horizontal spaces immediately before `//`
        int trimStart = start;
        while (trimStart > lineStart && (lfText.charAt(trimStart - 1) == ' ' || lfText.charAt(trimStart - 1) == '\t')) {
            trimStart--;
        }
        return new Span(relPath, trimStart, end, "", false);
    }

    static Span stripAnnotation(String relPath, String lfText, Pos annotationPos) {
        int start = Math.max(0, Math.min(annotationPos.startOffset(), lfText.length()));
        int end = Math.max(start, Math.min(annotationPos.endOffset(), lfText.length()));
        // If annotation sits alone on its own line, delete the whole line; else delete annotation + trailing space
        int lineStart = start;
        while (lineStart > 0 && lfText.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        int lineEnd = end;
        while (lineEnd < lfText.length() && lfText.charAt(lineEnd) != '\n') {
            lineEnd++;
        }
        if (lfText.substring(lineStart, start).isBlank() && lfText.substring(end, lineEnd).isBlank()) {
            int delEnd = lineEnd < lfText.length() ? lineEnd + 1 : lineEnd;
            return new Span(relPath, lineStart, delEnd, "", true);
        }
        int after = end;
        while (after < lineEnd && (lfText.charAt(after) == ' ' || lfText.charAt(after) == '\t')) {
            after++;
        }
        return new Span(relPath, start, after, "", false);
    }

    /**
     * Finds the {@code public} modifier keyword in the header of a declaration (skipping annotations,
     * comments, and string literals) and replaces it with {@code ""} (package-private) or {@code "private "}.
     */
    static Span narrowVisibility(String relPath, String lfText, Pos declPos, String targetVisibility) {
        int start = Math.max(0, Math.min(declPos.startOffset(), lfText.length()));
        int end = Math.max(start, Math.min(declPos.endOffset(), lfText.length()));
        int i = start;
        int parenDepth = 0;
        while (i < end) {
            char c = lfText.charAt(i);
            if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '/') {
                while (i < end && lfText.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < end && lfText.charAt(i + 1) == '*') {
                int close = lfText.indexOf("*/", i + 2);
                i = close >= 0 ? Math.min(end, close + 2) : end;
                continue;
            }
            if (c == '"') {
                i++;
                while (i < end) {
                    if (lfText.charAt(i) == '\\') {
                        i += 2;
                    } else if (lfText.charAt(i) == '"') {
                        i++;
                        break;
                    } else {
                        i++;
                    }
                }
                continue;
            }
            if (c == '(') {
                parenDepth++;
                i++;
                continue;
            }
            if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
                continue;
            }
            if (parenDepth == 0 && (c == '{' || c == ';')) {
                break;
            }
            if (parenDepth == 0 && c == 'p' && lfText.startsWith("public", i)) {
                boolean prevOk = i == start || !Character.isJavaIdentifierPart(lfText.charAt(i - 1));
                int afterWord = i + "public".length();
                boolean nextOk = afterWord < end && !Character.isJavaIdentifierPart(lfText.charAt(afterWord));
                if (prevOk && nextOk) {
                    if (targetVisibility.isEmpty()) {
                        int delEnd = afterWord;
                        while (delEnd < end && (lfText.charAt(delEnd) == ' ' || lfText.charAt(delEnd) == '\t')) {
                            delEnd++;
                        }
                        return new Span(relPath, i, delEnd, "", false);
                    }
                    return new Span(relPath, i, afterWord, targetVisibility, false);
                }
            }
            i++;
        }
        return null;
    }

    private static int extendBackOverComments(String text, int declLineStart) {
        int cur = declLineStart;
        while (cur > 0) {
            int prevEnd = cur - 1; // points to '\n'
            int prevStart = prevEnd;
            while (prevStart > 0 && text.charAt(prevStart - 1) != '\n') {
                prevStart--;
            }
            String line = text.substring(prevStart, prevEnd).trim();
            if (line.startsWith("//")) {
                if (isPreservedComment(line)) {
                    break;
                }
                cur = prevStart;
                continue;
            }
            if (line.endsWith("*/")) {
                int blockStart = findBlockCommentStart(text, prevEnd);
                if (blockStart >= 0) {
                    int blockLineStart = blockStart;
                    while (blockLineStart > 0 && text.charAt(blockLineStart - 1) != '\n') {
                        blockLineStart--;
                    }
                    if (text.substring(blockLineStart, blockStart).isBlank()) {
                        cur = blockLineStart;
                        continue;
                    }
                }
            }
            break;
        }
        return cur;
    }

    private static int findBlockCommentStart(String text, int endIdx) {
        int idx = text.lastIndexOf("/*", endIdx);
        if (idx < 0) return -1;
        // Make sure there isn't an earlier `*/` between idx and endIdx - 2
        int close = text.indexOf("*/", idx + 2);
        return close >= 0 && close <= endIdx ? idx : -1;
    }

    private static boolean isPreservedComment(String trimmed) {
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("// region")
                || lower.startsWith("// endregion")
                || lower.startsWith("// <editor-fold")
                || lower.startsWith("// </editor-fold")
                || lower.startsWith("// jakiri-ignore-file");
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
        Map<String, SourceFile> originals = new TreeMap<>();

        for (Map.Entry<String, List<Span>> e : byFile.entrySet()) {
            String rel = e.getKey();
            SourceFile sf = fileCache.get(rel);
            if (sf == null) {
                sf = SourceFile.read(projectRoot, rel);
                fileCache.put(rel, sf);
            }
            originals.put(rel, sf);

            List<Span> merged = mergeSpans(e.getValue());
            StringBuilder sb = new StringBuilder(sf.lfText().length());
            int cursor = 0;
            for (Span s : merged) {
                int st = Math.max(cursor, Math.min(s.start(), sf.lfText().length()));
                int en = Math.max(st, Math.min(s.end(), sf.lfText().length()));
                sb.append(sf.lfText(), cursor, st);
                sb.append(s.replacement());
                cursor = en;
            }
            sb.append(sf.lfText(), cursor, sf.lfText().length());
            String edited = tidyBlankLines(sb.toString());

            if (hasCodeDeclarations(sf.lfText()) && !hasCodeDeclarations(edited)) {
                deleted.add(sf.absPath());
            } else {
                overrides.put(sf.absPath(), edited);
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
                        prev.relPath(), prev.start(), Math.max(prev.end(), s.end()), "", prev.wholeLineDelete() || s.wholeLineDelete()
                ));
            } else if (s.start() >= prev.end()) {
                out.add(s);
            }
        }
        return out;
    }

    private static String tidyBlankLines(String text) {
        String collapsed = text.replaceAll("\n{3,}", "\n\n");
        return collapsed.replaceAll("\\{\n\n+", "{\n").replaceAll("\n\n+([ \t]*\\})", "\n$1");
    }

    static boolean hasCodeDeclarations(String lfText) {
        String stripped = lfText.replaceAll("/\\*[\\s\\S]*?\\*/", "").replaceAll("//[^\n]*", "");
        for (String line : stripped.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("package ") || t.startsWith("import ")) {
                continue;
            }
            return true;
        }
        return false;
    }
}
