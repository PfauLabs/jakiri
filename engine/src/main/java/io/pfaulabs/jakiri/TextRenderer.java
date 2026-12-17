package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Renders rustc-style OneMoreLint text output with ANSI colors, tab-safe snippet windowing,
 * {@code = evidence:}, {@code = fix:}, {@code = legit if:}, notes, and summary hints.
 */
@UtilityClass
public final class TextRenderer {
    private static final int TAB_WIDTH = 4;
    private static final int MAX_SNIPPET_WIDTH = 120;

    private static final String RESET = "\u001B[0m";
    private static final String BOLD = "\u001B[1m";
    private static final String BOLD_RED = "\u001B[1;31m";
    private static final String BOLD_YELLOW = "\u001B[1;33m";
    private static final String BOLD_CYAN = "\u001B[1;36m";
    private static final String BOLD_GREEN = "\u001B[1;32m";
    private static final String YELLOW = "\u001B[33m";

    private record SnippetWindow(String display, int caretOffset, int underlineLen) {}

    public static String render(Finding.Report report, Path projectRoot, boolean color, boolean fromPlugin) {
        var sb = new StringBuilder();
        var fileCache = new TreeMap<String, String[]>();

        for (var i = 0; i < report.findings().size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            appendFinding(sb, report.findings().get(i), projectRoot, fileCache, color);
        }

        appendNotes(sb, report, color);
        if (!report.findings().isEmpty() || !report.notes().isEmpty()) {
            sb.append('\n');
        }
        appendSummaryLine(sb, report, color);
        appendAutofixHint(sb, report, fromPlugin);
        return sb.toString();
    }

    private static void appendFinding(
            StringBuilder sb,
            Finding.Item f,
            Path projectRoot,
            Map<String, String[]> fileCache,
            boolean color
    ) {
        var sevColor = switch (f.rule().severity()) {
            case ERROR -> BOLD_RED;
            case WARNING -> BOLD_YELLOW;
            case INFO -> BOLD_CYAN;
        };
        sb.append(paint(color, sevColor, f.rule().severity().id() + "[" + f.rule().name() + "]"))
                .append(paint(color, BOLD, ": " + f.message()))
                .append('\n');

        if (f.pos() != null) {
            var gutter = Math.max(2, Integer.toString(f.pos().line()).length());
            sb.append(" ".repeat(gutter - 1))
                    .append(paint(color, BOLD_CYAN, "-->"))
                    .append(' ')
                    .append(f.pos().file()).append(':').append(f.pos().line()).append(':').append(f.pos().column())
                    .append('\n');

            var snippet = formatSnippet(f.pos(), projectRoot, fileCache, gutter, sevColor, color);
            if (snippet != null) {
                sb.append(snippet);
            } else {
                sb.append(" ".repeat(gutter)).append(' ').append(paint(color, BOLD_CYAN, "|")).append('\n');
            }
        }

        for (var ev : f.evidence()) {
            sb.append("   ").append(paint(color, BOLD_CYAN, "= evidence:")).append(' ').append(ev).append('\n');
        }
        sb.append("   ").append(paint(color, BOLD_CYAN, "=")).append(' ')
                .append(paint(color, BOLD_GREEN, "fix:")).append(' ').append(f.fix()).append('\n');
        sb.append("   ").append(paint(color, BOLD_CYAN, "=")).append(' ')
                .append(paint(color, YELLOW, "legit if:")).append(' ').append(f.legitIf()).append('\n');
    }

    private static void appendNotes(StringBuilder sb, Finding.Report report, boolean color) {
        if (report.notes().isEmpty()) {
            return;
        }
        if (!report.findings().isEmpty()) {
            sb.append('\n');
        }
        for (var n : report.notes()) {
            sb.append(paint(color, BOLD_CYAN, "note")).append(": ").append(n.message()).append('\n');
            if (n.pos() != null) {
                sb.append("  ").append(paint(color, BOLD_CYAN, "-->")).append(' ')
                        .append(n.pos().file()).append(':').append(n.pos().line()).append(':').append(n.pos().column())
                        .append('\n');
            }
        }
    }

    private static void appendSummaryLine(StringBuilder sb, Finding.Report report, boolean color) {
        var tail = formatCountsTail(report.suppressed(), report.baselined());
        if (report.findings().isEmpty()) {
            sb.append("jakiri: no findings").append(tail).append('\n');
            return;
        }
        var files = new TreeSet<String>();
        for (var f : report.findings()) {
            if (f.pos() != null) {
                files.add(f.pos().file());
            }
        }
        var count = report.findings().size();
        var summary = count + (count == 1 ? " finding" : " findings")
                + (files.isEmpty() ? "" : " in " + files.size() + (files.size() == 1 ? " file" : " files"))
                + tail;
        sb.append(paint(color, BOLD, summary)).append('\n');
    }

    private static void appendAutofixHint(StringBuilder sb, Finding.Report report, boolean fromPlugin) {
        var fixableFindings = report.findings().stream().filter(Finding.Item::fixable).count();
        var removableNotes = report.notes().stream()
                .filter(n -> n.unusedSuppression() != null
                        && !n.unusedSuppression().isAnnotation()
                        && n.pos() != null)
                .count();
        if (fixableFindings == 0 && removableNotes == 0) {
            return;
        }
        var cmd = fromPlugin ? "the `jakiriFix` task" : "`jakiri fix`";
        sb.append("jakiri: ").append(cmd).append(" can ");
        if (fixableFindings > 0 && removableNotes > 0) {
            sb.append("fix ").append(fixableFindings).append(" of them and remove ")
                    .append(removableNotes).append(removableNotes == 1 ? " unused suppression" : " unused suppressions");
        } else if (fixableFindings > 0) {
            var qty = fixableFindings == report.findings().size() ? "all" : Long.toString(fixableFindings);
            sb.append("fix ").append(qty).append(" of them");
        } else {
            sb.append("remove ").append(removableNotes)
                    .append(removableNotes == 1 ? " unused suppression" : " unused suppressions");
        }
        sb.append(" by itself\n");
    }

    private static String formatCountsTail(int suppressed, int baselined) {
        if (suppressed == 0 && baselined == 0) return "";
        var sb = new StringBuilder(" (");
        if (suppressed > 0) sb.append(suppressed).append(" suppressed");
        if (baselined > 0) {
            if (suppressed > 0) sb.append(", ");
            sb.append(baselined).append(" baselined");
        }
        return sb.append(')').toString();
    }

    private static String formatSnippet(
            Pos pos,
            Path projectRoot,
            Map<String, String[]> cache,
            int gutter,
            String caretColor,
            boolean color
    ) {
        var lines = loadLines(pos.file(), projectRoot, cache);
        if (lines == null || pos.line() < 1 || pos.line() > lines.length) {
            return null;
        }
        var raw = lines[pos.line() - 1];
        if (raw.endsWith("\r")) {
            raw = raw.substring(0, raw.length() - 1);
        }

        var win = buildSnippetWindow(raw, pos);
        var pad = " ".repeat(gutter);
        var lineNumStr = String.format("%" + gutter + "d", pos.line());
        var pipe = paint(color, BOLD_CYAN, "|");

        return pad + " " + pipe + "\n"
                + paint(color, BOLD_CYAN, lineNumStr) + " " + pipe + " " + win.display() + "\n"
                + pad + " " + pipe + " " + " ".repeat(Math.max(0, win.caretOffset()))
                + paint(color, caretColor, "^".repeat(win.underlineLen())) + "\n";
    }

    private static SnippetWindow buildSnippetWindow(String raw, Pos pos) {
        var expanded = new StringBuilder();
        var visStart = 0;
        var visEnd = 0;
        var col1 = Math.max(1, pos.column());
        var endCol1 = (pos.endLine() == pos.line() && pos.endColumn() > pos.column())
                ? pos.endColumn()
                : raw.length() + 1;

        for (var i = 0; i < raw.length(); i++) {
            if (i == col1 - 1) visStart = expanded.length();
            if (i == endCol1 - 1) visEnd = expanded.length();
            var c = raw.charAt(i);
            if (c == '\t') {
                expanded.append(" ".repeat(TAB_WIDTH - (expanded.length() % TAB_WIDTH)));
            } else {
                expanded.append(c);
            }
        }
        if (col1 - 1 >= raw.length()) visStart = expanded.length();
        if (endCol1 - 1 >= raw.length()) visEnd = expanded.length();
        var underlineLen = Math.max(1, visEnd - visStart);

        var display = expanded.toString();
        var caretOffset = visStart;
        if (display.length() > MAX_SNIPPET_WIDTH) {
            var winStart = Math.max(0, visStart - 30);
            var winEnd = Math.min(display.length(), winStart + MAX_SNIPPET_WIDTH);
            var windowed = new StringBuilder();
            if (winStart > 0) {
                windowed.append('…');
                caretOffset = (visStart - winStart) + 1;
            }
            windowed.append(display, winStart, winEnd);
            if (winEnd < display.length()) windowed.append('…');
            display = windowed.toString();
            underlineLen = Math.min(underlineLen, Math.max(1, display.length() - caretOffset));
        }
        return new SnippetWindow(display, caretOffset, underlineLen);
    }

    private static String[] loadLines(String relPath, Path projectRoot, Map<String, String[]> cache) {
        if (cache.containsKey(relPath)) return cache.get(relPath);
        var p = projectRoot.resolve(relPath);
        if (!Files.isRegularFile(p)) {
            cache.put(relPath, null);
            return null;
        }
        try {
            var content = Files.readString(p, StandardCharsets.UTF_8);
            if (!content.isEmpty() && content.charAt(0) == '\uFEFF') content = content.substring(1);
            var lines = content.split("\n", -1);
            cache.put(relPath, lines);
            return lines;
        } catch (IOException ignored) {
            cache.put(relPath, null);
            return null;
        }
    }

    private static String paint(boolean color, String code, String text) {
        return color ? code + text + RESET : text;
    }
}
