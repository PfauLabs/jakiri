package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Impact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Renders rustc-style OneMoreLint text output with ANSI colors, tab-safe snippet windowing,
/// `= evidence:`, `= fix:`, `= legit if:`, notes, and summary hints.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class TextRenderer {
    private static final int TAB_WIDTH = 4;
    private static final int MAX_SNIPPET_WIDTH = 120;
    private static final String[] MISSING_LINES = new String[0];

    private static final String RESET = "\u001B[0m";
    private static final String BOLD = "\u001B[1m";
    private static final String BOLD_RED = "\u001B[1;31m";
    private static final String BOLD_YELLOW = "\u001B[1;33m";
    private static final String BOLD_CYAN = "\u001B[1;36m";
    private static final String BOLD_GREEN = "\u001B[1;32m";
    private static final String YELLOW = "\u001B[33m";

    private record SnippetWindow(String display, int caretOffset, int underlineLen) {}

    private final Path projectRoot;
    private final boolean color;
    private final boolean fromPlugin;
    private final Map<String, String[]> fileCache = new TreeMap<>();
    private final StringBuilder sb = new StringBuilder();

    static String render(Finding.Report report, Path projectRoot, boolean color, boolean fromPlugin) {
        return new TextRenderer(projectRoot, color, fromPlugin).renderReport(report);
    }

    private String renderReport(Finding.Report report) {
        for (var i = 0; i < report.findings().size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            appendFinding(report.findings().get(i));
        }

        appendNotes(report);
        if (!report.findings().isEmpty() || !report.notes().isEmpty()) {
            sb.append('\n');
        }
        appendFirst(report);
        appendSummaryLine(report);
        appendAutofixHint(report);
        return sb.toString();
    }

    private void appendFinding(Finding.Item f) {
        var sevColor = switch (f.rule().severity()) {
            case ERROR -> BOLD_RED;
            case WARNING -> BOLD_YELLOW;
            case INFO -> BOLD_CYAN;
        };
        sb.append(paint(sevColor, f.rule().severity().id() + "[" + f.rule().name() + "]"))
                .append(paint(BOLD, ": " + f.message()))
                .append('\n');

        var gutter = Math.max(2, Integer.toString(f.pos().line()).length());
        sb.repeat(' ', gutter - 1)
                .append(paint(BOLD_CYAN, "-->"))
                .append(' ')
                .append(f.pos().location())
                .append('\n');

        var snippet = formatSnippet(f.pos(), gutter, sevColor);
        if (snippet != null) {
            sb.append(snippet);
        } else {
            sb.repeat(' ', gutter).append(' ').append(paint(BOLD_CYAN, "|")).append('\n');
        }

        for (var ev : f.evidence()) {
            sb.append("   ")
                    .append(paint(BOLD_CYAN, "= evidence:"))
                    .append(' ')
                    .append(ev)
                    .append('\n');
        }
        sb.append("   ")
                .append(paint(BOLD_CYAN, "="))
                .append(' ')
                .append(paint(BOLD_GREEN, "fix:"))
                .append(' ')
                .append(f.fix())
                .append('\n');
        sb.append("   ")
                .append(paint(BOLD_CYAN, "="))
                .append(' ')
                .append(paint(YELLOW, "legit if:"))
                .append(' ')
                .append(f.legitIf())
                .append('\n');
    }

    private void appendNotes(Finding.Report report) {
        if (report.notes().isEmpty()) {
            return;
        }
        if (!report.findings().isEmpty()) {
            sb.append('\n');
        }
        for (var n : report.notes()) {
            sb.append(paint(BOLD_CYAN, "note")).append(": ").append(n.message()).append('\n');
            if (n.pos() != null) {
                sb.append("  ")
                        .append(paint(BOLD_CYAN, "-->"))
                        .append(' ')
                        .append(n.pos().location())
                        .append('\n');
            }
        }
    }

    /// The end of the output is what people see in a terminal, so what matters most is there once more.
    private void appendFirst(Finding.Report report) {
        var first = FirstFindings.in(report.findings());
        if (first.isEmpty()) {
            return;
        }
        sb.append(paint(BOLD, "look at these first:")).append('\n');
        for (var f : first) {
            sb.append("  ")
                    .append(paint(BOLD_RED, f.rule().name()))
                    .append(": ")
                    .append(f.message())
                    .append("\n    ")
                    .append(paint(BOLD_CYAN, "-->"))
                    .append(' ')
                    .append(f.pos().location())
                    .append('\n');
        }
        sb.append('\n');
    }

    private void appendSummaryLine(Finding.Report report) {
        var tail = formatCountsTail(report);
        if (report.findings().isEmpty()) {
            sb.append("jakiri: no findings").append(tail).append('\n');
            return;
        }
        var files = new TreeSet<String>();
        for (var f : report.findings()) {
            files.add(f.pos().file());
        }
        var count = report.findings().size();
        var summary = count
                + (count == 1 ? " finding" : " findings")
                + " in "
                + files.size()
                + (files.size() == 1 ? " file" : " files")
                + formatBugs(report)
                + tail;
        sb.append(paint(BOLD, summary)).append('\n');
    }

    private static String formatBugs(Finding.Report report) {
        var bugs = report.findings().stream()
                .filter(f -> Impact.of(f.rule()) != Impact.LOW)
                .count();
        return bugs == 0 || bugs == report.findings().size() ? "" : ", " + bugs + (bugs == 1 ? " bug" : " bugs");
    }

    private void appendAutofixHint(Finding.Report report) {
        var fixableFindings =
                report.findings().stream().filter(Finding.Item::fixable).count();
        var removableNotes = report.notes().stream()
                .filter(n ->
                        n.unusedSuppression() != null && !n.unusedSuppression().isAnnotation() && n.pos() != null)
                .count();
        if (fixableFindings == 0 && removableNotes == 0) {
            return;
        }
        var cmd = fromPlugin ? "the `jakiriFix` task" : "`jakiri fix`";
        sb.append("jakiri: ").append(cmd).append(" can ");
        if (fixableFindings > 0 && removableNotes > 0) {
            sb.append("fix ")
                    .append(fixableFindings)
                    .append(" of them and remove ")
                    .append(removableNotes)
                    .append(removableNotes == 1 ? " unused suppression" : " unused suppressions");
        } else if (fixableFindings > 0) {
            var qty = fixableFindings == report.findings().size() ? "all" : Long.toString(fixableFindings);
            sb.append("fix ").append(qty).append(" of them");
        } else {
            sb.append("remove ")
                    .append(removableNotes)
                    .append(removableNotes == 1 ? " unused suppression" : " unused suppressions");
        }
        sb.append(" by itself\n");
    }

    private static String formatCountsTail(Finding.Report report) {
        var hidden = new ArrayList<String>();
        if (report.suppressed() > 0) hidden.add(report.suppressed() + " suppressed");
        if (report.baselined() > 0) hidden.add(report.baselined() + " baselined");
        if (report.preexisting() > 0) hidden.add(report.preexisting() + " not new since " + report.since());
        return hidden.isEmpty() ? "" : " (" + String.join(", ", hidden) + ")";
    }

    private @Nullable String formatSnippet(Pos pos, int gutter, String caretColor) {
        var lines = loadLines(pos.file());
        if (pos.line() < 1 || pos.line() > lines.length) {
            return null;
        }
        var raw = lines[pos.line() - 1];
        if (raw.endsWith("\r")) {
            raw = raw.substring(0, raw.length() - 1);
        }

        var win = buildSnippetWindow(raw, pos);
        var pad = " ".repeat(gutter);
        var rawLineNum = Integer.toString(pos.line());
        var lineNumStr = " ".repeat(Math.max(0, gutter - rawLineNum.length())) + rawLineNum;
        var pipe = paint(BOLD_CYAN, "|");

        return pad + " " + pipe + "\n"
                + paint(BOLD_CYAN, lineNumStr) + " " + pipe + " " + win.display() + "\n"
                + pad + " " + pipe + " " + " ".repeat(Math.max(0, win.caretOffset()))
                + paint(caretColor, "^".repeat(win.underlineLen())) + "\n";
    }

    private static SnippetWindow buildSnippetWindow(String raw, Pos pos) {
        var expanded = new StringBuilder();
        var visStart = 0;
        var visEnd = 0;
        var col1 = Math.max(1, pos.column());
        var endCol1 =
                (pos.endLine() == pos.line() && pos.endColumn() > pos.column()) ? pos.endColumn() : raw.length() + 1;

        for (var i = 0; i < raw.length(); i++) {
            if (i == col1 - 1) visStart = expanded.length();
            if (i == endCol1 - 1) visEnd = expanded.length();
            var c = raw.charAt(i);
            if (c == '\t') {
                expanded.repeat(' ', TAB_WIDTH - (expanded.length() % TAB_WIDTH));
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

    private String[] loadLines(String relPath) {
        var cached = fileCache.get(relPath);
        if (cached != null) return cached;
        var p = projectRoot.resolve(relPath);
        if (!Files.isRegularFile(p)) {
            fileCache.put(relPath, MISSING_LINES);
            return MISSING_LINES;
        }
        try {
            var content = Files.readString(p, StandardCharsets.UTF_8);
            if (!content.isEmpty() && content.charAt(0) == '\uFEFF') content = content.substring(1);
            var lines = content.split("\n", -1);
            fileCache.put(relPath, lines);
            return lines;
        } catch (IOException ignored) {
            fileCache.put(relPath, MISSING_LINES);
            return MISSING_LINES;
        }
    }

    private String paint(String code, String text) {
        return color ? code + text + RESET : text;
    }
}
