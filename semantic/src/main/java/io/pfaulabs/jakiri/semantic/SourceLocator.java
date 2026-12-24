package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import io.pfaulabs.jakiri.semantic.DirectiveScanner.LineTable;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Computes source positions, declaration-name spans, and statement ranges
 * for a single {@link CompilationUnitTree}.
 */
@RequiredArgsConstructor
final class SourceLocator {
    private final CompilationUnitTree cu;
    private final SourcePositions positions;
    private final String relPath;
    private final String sourceText;
    private final LineTable lineTable;

    long startOffset(Tree tree) {
        return positions.getStartPosition(cu, tree);
    }

    long endOffset(Tree tree) {
        return positions.getEndPosition(cu, tree);
    }

    private Pos emptyPos() {
        return new Pos(relPath, 0, 0, 1, 1, 1, 1);
    }

    private int clampOffset(long offset) {
        return (int) Math.max(0, Math.min(offset, sourceText.length()));
    }

    Pos posOfOffsets(long start, long end) {
        if (start < 0) {
            return emptyPos();
        }
        return lineTable.posOf(relPath, (int) start, (int) Math.max(end, start));
    }

    Pos treePos(Tree tree) {
        return posOfOffsets(positions.getStartPosition(cu, tree), positions.getEndPosition(cu, tree));
    }

    Pos namePos(Tree tree, String name) {
        var start = positions.getStartPosition(cu, tree);
        var end = positions.getEndPosition(cu, tree);
        if (start < 0) {
            return emptyPos();
        }
        return namePosFromIndex(start, end, name, findHeaderIndex(start, end, name));
    }

    int findHeaderIndex(long start, long end, String name) {
        if (start < 0 || name.isEmpty() || name.equals("<init>")) {
            return -1;
        }
        return findIdentifierInRange(clampOffset(start), clampOffset(Math.max(end, start)), name, true, false);
    }

    Pos namePosFromIndex(long start, long end, String name, int headerIdx) {
        if (start < 0) {
            return emptyPos();
        }
        if (headerIdx >= 0 && !name.isEmpty()) {
            return lineTable.posOf(relPath, headerIdx, headerIdx + name.length());
        }
        var s = clampOffset(start);
        var e = clampOffset(Math.max(end, start));
        return lineTable.posOf(relPath, s, Math.min(e, s + Math.max(1, name.length())));
    }

    String slice(Pos pos) {
        var s = clampOffset(pos.startOffset());
        var e = Math.max(s, clampOffset(pos.endOffset()));
        return sourceText.substring(s, e);
    }

    String restOfLineAfter(int offset) {
        var s = clampOffset(offset);
        var nl = sourceText.indexOf('\n', s);
        return sourceText.substring(s, nl >= 0 ? nl : sourceText.length());
    }

    @Nullable Pos enclosingStatementPos(TreePath path) {
        for (var p = path; p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof ExpressionStatementTree est) {
                var parent = p.getParentPath();
                return parent != null && parent.getLeaf() instanceof BlockTree ? treePos(est) : null;
            }
            if (p.getLeaf() instanceof BlockTree || p.getLeaf() instanceof MethodTree) {
                break;
            }
        }
        return null;
    }

    boolean isExplicitAnnotation(AnnotationTree at, String simpleName) {
        var start = positions.getStartPosition(cu, at);
        if (start < 0 || start >= sourceText.length() || sourceText.charAt((int) start) != '@') {
            return false;
        }
        var n = sourceText.length();
        var i = JavaLex.skipSpacesAndComments(sourceText, (int) start + 1, n);
        var nameStart = i;
        while (i < n && (Character.isJavaIdentifierPart(sourceText.charAt(i)) || sourceText.charAt(i) == '.')) {
            i++;
        }
        var raw = sourceText.substring(nameStart, i);
        return raw.equals(simpleName) || raw.endsWith("." + simpleName);
    }

    boolean hasMethodOrCtorHeader(long start, long end, String name) {
        return isDeclaredWithin(start, end, name, true);
    }

    boolean hasFieldDeclaration(long start, long end, String name) {
        return isDeclaredWithin(start, end, name, false);
    }

    private boolean isDeclaredWithin(long start, long end, String name, boolean isExecutable) {
        if (start < 0 || end <= start || name.isEmpty()) return false;
        return findIdentifierInRange(clampOffset(start), clampOffset(end), name, isExecutable, isExecutable) >= 0;
    }

    boolean hasClassHeader(long start, long end, String name) {
        if (start < 0 || end <= start || name.isEmpty()) return false;
        var s = clampOffset(start);
        var e = clampOffset(end);
        var classIdx = findIdentifierInRange(s, e, "class", true, false);
        if (classIdx < 0) return false;
        var afterClass = JavaLex.skipSpacesAndComments(sourceText, classIdx + "class".length(), e);
        if (!sourceText.startsWith(name, afterClass)) return false;
        var afterName = afterClass + name.length();
        return afterName >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(afterName));
    }

    private int findIdentifierInRange(
            int start, int limit, String name, boolean stopAtBodyOrSemi, boolean requireOpenParen) {
        if (name.isEmpty()) {
            return -1;
        }
        var firstChar = name.charAt(0);
        var n = Math.min(limit, sourceText.length());
        var i = start;
        while (i < n) {
            var c = sourceText.charAt(i);
            var next = i + 1 < n ? sourceText.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                i = JavaLex.skipLineComment(sourceText, i + 2, n);
            } else if (c == '/' && next == '*') {
                i = JavaLex.skipBlockComment(sourceText, i + 2, n);
            } else if (c == '"' || c == '\'') {
                i = JavaLex.skipQuotedLiteral(sourceText, i, n);
            } else if (c == '@') {
                i = JavaLex.skipAnnotationHeader(sourceText, i, n);
            } else if (stopAtBodyOrSemi && (c == '{' || c == ';')) {
                return -1;
            } else if (c == firstChar && matchesIdentifierAt(i, n, name, requireOpenParen)) {
                return i;
            } else {
                i++;
            }
        }
        return -1;
    }

    private boolean matchesIdentifierAt(int i, int n, String name, boolean requireOpenParen) {
        if (!sourceText.startsWith(name, i)) {
            return false;
        }
        var leftOk = i == 0
                || (!Character.isJavaIdentifierPart(sourceText.charAt(i - 1)) && sourceText.charAt(i - 1) != '.');
        var after = i + name.length();
        var rightOk = after >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(after));
        if (!leftOk || !rightOk) {
            return false;
        }
        if (!requireOpenParen) {
            return true;
        }
        var nextNonWs = JavaLex.skipSpacesAndComments(sourceText, after, n);
        return nextNonWs < n && sourceText.charAt(nextNonWs) == '(';
    }
}
