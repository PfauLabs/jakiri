package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import io.pfaulabs.jakiri.semantic.DirectiveScanner.LineTable;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;

/**
 * Computes source positions, declaration-name spans, statement ranges, and expression purity
 * for a single {@link CompilationUnitTree}.
 */
@RequiredArgsConstructor
final class SourceLocator {
    private static final Set<String> KNOWN_PURE_NEW_TYPES = Set.of(
            "ArrayList", "HashMap", "LinkedHashMap", "HashSet",
            "TreeMap", "TreeSet", "AtomicReference", "AtomicInteger",
            "AtomicLong", "AtomicBoolean", "ConcurrentHashMap", "StringBuilder"
    );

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

    Pos posOfOffsets(long start, long end) {
        if (start < 0) {
            return new Pos(relPath, 0, 0, 1, 1, 1, 1);
        }
        if (end < start) {
            end = start;
        }
        return lineTable.posOf(relPath, (int) start, (int) end);
    }

    Pos treePos(Tree tree) {
        return posOfOffsets(positions.getStartPosition(cu, tree), positions.getEndPosition(cu, tree));
    }

    Pos namePos(Tree tree, String name) {
        var start = positions.getStartPosition(cu, tree);
        var end = positions.getEndPosition(cu, tree);
        if (start < 0) {
            return new Pos(relPath, 0, 0, 1, 1, 1, 1);
        }
        return namePosFromIndex(start, end, name, findHeaderIndex(start, end, name));
    }

    int findHeaderIndex(long start, long end, String name) {
        if (start < 0 || name == null || name.isEmpty() || name.equals("<init>")) {
            return -1;
        }
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(Math.max(end, start), sourceText.length());
        return findIdentifierInRange(s, e, name, true, false);
    }

    Pos namePosFromIndex(long start, long end, String name, int headerIdx) {
        if (start < 0) {
            return new Pos(relPath, 0, 0, 1, 1, 1, 1);
        }
        if (headerIdx >= 0 && name != null && !name.isEmpty()) {
            return lineTable.posOf(relPath, headerIdx, headerIdx + name.length());
        }
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(Math.max(end, start), sourceText.length());
        return lineTable.posOf(relPath, s, Math.min(e, s + Math.max(1, name == null ? 1 : name.length())));
    }

    String slice(Pos pos) {
        var s = Math.max(0, Math.min(pos.startOffset(), sourceText.length()));
        var e = Math.max(s, Math.min(pos.endOffset(), sourceText.length()));
        return sourceText.substring(s, e);
    }

    Pos enclosingStatementPos(TreePath path) {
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
        var i = skipSpacesAndComments(sourceText, (int) start + 1, n);
        var nameStart = i;
        while (i < n && (Character.isJavaIdentifierPart(sourceText.charAt(i)) || sourceText.charAt(i) == '.')) {
            i++;
        }
        var raw = sourceText.substring(nameStart, i);
        return raw.equals(simpleName) || raw.endsWith("." + simpleName);
    }

    boolean hasMethodOrCtorHeader(long start, long end, String name) {
        if (start < 0 || end <= start || name == null || name.isEmpty()) return false;
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(end, sourceText.length());
        return findIdentifierInRange(s, e, name, true, true) >= 0;
    }

    boolean hasFieldDeclaration(long start, long end, String name) {
        if (start < 0 || end <= start || name == null || name.isEmpty()) return false;
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(end, sourceText.length());
        return findIdentifierInRange(s, e, name, false, false) >= 0;
    }

    boolean hasClassHeader(long start, long end, String name) {
        if (start < 0 || end <= start || name == null || name.isEmpty()) return false;
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(end, sourceText.length());
        var classIdx = findIdentifierInRange(s, e, "class", true, false);
        if (classIdx < 0) return false;
        var afterClass = skipSpacesAndComments(sourceText, classIdx + "class".length(), e);
        if (!sourceText.startsWith(name, afterClass)) return false;
        var afterName = afterClass + name.length();
        return afterName >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(afterName));
    }

    private int findIdentifierInRange(int start, int limit, String name, boolean stopAtBodyOrSemi, boolean requireOpenParen) {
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
                i = skipLineComment(sourceText, i + 2, n);
            } else if (c == '/' && next == '*') {
                i = skipBlockComment(sourceText, i + 2, n);
            } else if (c == '"' || c == '\'') {
                i = skipQuotedLiteral(sourceText, i, n);
            } else if (c == '@') {
                i = skipAnnotationHeader(sourceText, i, n);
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
        var leftOk = i == 0 || (!Character.isJavaIdentifierPart(sourceText.charAt(i - 1)) && sourceText.charAt(i - 1) != '.');
        var after = i + name.length();
        var rightOk = after >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(after));
        if (!leftOk || !rightOk) {
            return false;
        }
        if (!requireOpenParen) {
            return true;
        }
        var nextNonWs = skipSpacesAndComments(sourceText, after, n);
        return nextNonWs < n && sourceText.charAt(nextNonWs) == '(';
    }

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

    static int skipQuotedLiteral(String text, int i, int n) {
        var quote = text.charAt(i);
        if (quote == '"' && i + 2 < n && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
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
            } else if (c == '"' && i + 2 < n && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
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

    static boolean isPureExpr(ExpressionTree expr) {
        if (expr == null) return true;
        return switch (expr) {
            case LiteralTree ignored -> true;
            case IdentifierTree ignored -> true;
            case MemberSelectTree ms -> isPureExpr(ms.getExpression());
            case ParenthesizedTree pt -> isPureExpr(pt.getExpression());
            case TypeCastTree tc -> isPureExpr(tc.getExpression());
            case BinaryTree bt -> isPureExpr(bt.getLeftOperand()) && isPureExpr(bt.getRightOperand());
            case UnaryTree ut -> switch (ut.getKind()) {
                case POSTFIX_INCREMENT, POSTFIX_DECREMENT, PREFIX_INCREMENT, PREFIX_DECREMENT -> false;
                default -> isPureExpr(ut.getExpression());
            };
            case ConditionalExpressionTree ce -> isPureExpr(ce.getCondition())
                    && isPureExpr(ce.getTrueExpression()) && isPureExpr(ce.getFalseExpression());
            case NewClassTree nc -> isKnownPureNewType(nc.getIdentifier()) && areAllArgsPure(nc.getArguments());
            default -> false;
        };
    }

    private static boolean isKnownPureNewType(ExpressionTree idTree) {
        Tree t = idTree;
        if (t instanceof ParameterizedTypeTree pt) {
            t = pt.getType();
        }
        if (t instanceof IdentifierTree id) {
            return KNOWN_PURE_NEW_TYPES.contains(id.getName().toString());
        }
        return false;
    }

    static boolean areAllArgsPure(List<? extends ExpressionTree> args) {
        for (var arg : args) {
            if (!isPureExpr(arg)) return false;
        }
        return true;
    }
}
