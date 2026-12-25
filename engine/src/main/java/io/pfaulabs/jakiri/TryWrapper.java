package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.FixEdits.Span;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.JavaLex;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Turns `var in = open(); ...` into `try (var in = open()) { ... }`, up to the end of the block.
@UtilityClass
final class TryWrapper {
    private static final String INDENT = "    ";
    private static final Pattern DECLARATION =
            Pattern.compile("(?:final\\s+)?[\\w.]+(?:<[^=;]*>)?\\s+(\\w+)\\s*=[^;{}]*", Pattern.DOTALL);

    /// The changed part of the block, or null if the source has another shape.
    static @Nullable Span wrap(String relPath, String source, Pos opened) {
        var start = startOfStatement(source, opened.startOffset());
        var end = endOf(source, opened.endOffset(), ';');
        var blockEnd = end < 0 ? -1 : endOf(source, end + 1, '}');
        var declaration = blockEnd < 0 ? null : DECLARATION.matcher(source.substring(start, opened.startOffset()));
        if (declaration == null || !declaration.matches()) {
            return null;
        }
        var lineStart = source.lastIndexOf('\n', start) + 1;
        var bodyEnd = source.lastIndexOf('\n', blockEnd) + 1;
        var indent = source.substring(lineStart, start);
        if (bodyEnd <= end
                || !indent.isBlank()
                || !source.substring(bodyEnd, blockEnd).isBlank()) {
            return null;
        }
        var body = source.substring(end + 1, bodyEnd);
        if (body.isBlank() || body.contains("finally")) {
            return null;
        }
        var close = Pattern.compile("(?m)^[ \\t]*" + declaration.group(1) + "\\.close\\(\\);[ \\t]*\\n");
        var inner = close.matcher(body)
                .replaceAll("")
                .lines()
                .map(line -> line.isBlank() ? line : INDENT + line)
                .collect(Collectors.joining("\n"))
                .stripTrailing();
        return new Span(
                relPath,
                start,
                bodyEnd,
                "try (" + source.substring(start, end) + ") {" + inner + "\n" + indent + "}\n");
    }

    private static int startOfStatement(String source, int inside) {
        var at = inside;
        while (at > 0 && ";{}".indexOf(source.charAt(at - 1)) < 0) {
            at--;
        }
        return JavaLex.skipSpacesAndComments(source, at, inside);
    }

    /// The place of a character that closes what is around `from`, past nested brackets, strings and comments.
    private static int endOf(String source, int from, char wanted) {
        var depth = 0;
        for (var i = from; i < source.length(); ) {
            var c = source.charAt(i);
            if (depth == 0 && c == wanted) {
                return i;
            }
            if (c == '"' || c == '\'') {
                i = JavaLex.skipQuotedLiteral(source, i, source.length());
                continue;
            }
            var next = JavaLex.skipSpacesAndComments(source, i, source.length());
            if (next > i) {
                i = next;
                continue;
            }
            if ("({[".indexOf(c) >= 0) {
                depth++;
            } else if (")}]".indexOf(c) >= 0) {
                depth--;
            }
            i++;
        }
        return -1;
    }
}
