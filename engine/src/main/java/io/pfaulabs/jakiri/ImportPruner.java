package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.FixEdits.DeletionSeam;
import io.pfaulabs.jakiri.semantic.JavaLex;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/// Prunes single-type and single-static `import` lines that became unused specifically
/// because of autofix edits, preserving wildcard imports, Javadoc references, and pre-existing
/// unused imports.
@UtilityClass
final class ImportPruner {
    private record ImportLine(int start, int end, String simpleName) {}

    private static final Pattern SINGLE_IMPORT_PATTERN = Pattern.compile(
            "^\\s*import\\s+(?:static\\s+)?([A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+)\\s*;\\s*$");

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
        FixEdits.tidyDeletionSeams(sb, seams);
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
        if (trimmed.isEmpty()
                || trimmed.startsWith("//")
                || trimmed.startsWith("package ")
                || trimmed.startsWith("@")
                || trimmed.startsWith("import ")) {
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
                var end = nl >= 0 ? nl : len;
                // A Markdown comment links to types as `[Type]`.
                if (i + 2 < len && text.charAt(i + 2) == '/') {
                    collectIdentifiersInSlice(text, i + 3, end, idents);
                }
                i = end;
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
            if (c == '"' || c == '\'') {
                atLineStart = false;
                i = JavaLex.skipQuotedLiteral(text, i, len);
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
