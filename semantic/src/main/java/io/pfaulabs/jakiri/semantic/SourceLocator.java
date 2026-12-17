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

    int sourceLength() {
        return sourceText.length();
    }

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
        var headerIdx = -1;
        if (name != null && !name.isEmpty() && !name.equals("<init>")) {
            var s = (int) Math.min(start, sourceText.length());
            var e = (int) Math.min(Math.max(end, start), sourceText.length());
            headerIdx = findIdentifierInHeader(s, Math.min(e, s + 600), name);
        }
        return namePosFromIndex(start, end, name, headerIdx);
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
                return treePos(est);
            }
            if (p.getLeaf() instanceof BlockTree || p.getLeaf() instanceof MethodTree) {
                break;
            }
        }
        return null;
    }

    int findIdentifierInHeader(int start, int limit, String name) {
        return findIdentifierInRange(start, limit, name, true, false);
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
        var afterClass = skipSpacesAndComments(classIdx + "class".length(), e);
        if (!sourceText.startsWith(name, afterClass)) return false;
        var afterName = afterClass + name.length();
        return afterName >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(afterName));
    }

    private int findIdentifierInRange(int start, int limit, String name, boolean stopAtBodyOrSemi, boolean requireOpenParen) {
        if (name.isEmpty()) return -1;
        var firstChar = name.charAt(0);
        var n = Math.min(limit, sourceText.length());
        var i = start;
        var inLineComment = false;
        var inBlockComment = false;
        var inString = false;
        var inChar = false;
        while (i < n) {
            var c = sourceText.charAt(i);
            var next = i + 1 < n ? sourceText.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                i++;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i += 2;
                } else {
                    i++;
                }
                continue;
            }
            if (inString) {
                if (c == '\\') i += 2;
                else {
                    if (c == '"') inString = false;
                    i++;
                }
                continue;
            }
            if (inChar) {
                if (c == '\\') i += 2;
                else {
                    if (c == '\'') inChar = false;
                    i++;
                }
                continue;
            }
            if (c == '/' && next == '/') {
                inLineComment = true;
                i += 2;
                continue;
            }
            if (c == '/' && next == '*') {
                inBlockComment = true;
                i += 2;
                continue;
            }
            if (c == '"') {
                inString = true;
                i++;
                continue;
            }
            if (c == '\'') {
                inChar = true;
                i++;
                continue;
            }
            if (c == '@') {
                i = skipAnnotationHeader(i, n);
                continue;
            }
            if (stopAtBodyOrSemi && (c == '{' || c == ';')) {
                break;
            }
            if (c == firstChar && sourceText.startsWith(name, i)) {
                var leftOk = i == 0 || (!Character.isJavaIdentifierPart(sourceText.charAt(i - 1)) && sourceText.charAt(i - 1) != '.');
                var after = i + name.length();
                var rightOk = after >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(after));
                if (leftOk && rightOk) {
                    if (!requireOpenParen) {
                        return i;
                    }
                    var nextNonWs = skipSpacesAndComments(after, n);
                    if (nextNonWs < n && sourceText.charAt(nextNonWs) == '(') {
                        return i;
                    }
                }
            }
            i++;
        }
        return -1;
    }

    private int skipSpacesAndComments(int i, int n) {
        while (i < n) {
            var c = sourceText.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && i + 1 < n && sourceText.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && sourceText.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && sourceText.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(sourceText.charAt(i) == '*' && sourceText.charAt(i + 1) == '/')) i++;
                i = Math.min(n, i + 2);
            } else {
                break;
            }
        }
        return i;
    }

    private int skipAnnotationHeader(int i, int n) {
        i++;
        while (i < n && (Character.isJavaIdentifierPart(sourceText.charAt(i)) || sourceText.charAt(i) == '.')) {
            i++;
        }
        if (i < n && sourceText.charAt(i) == '(') {
            var depth = 1;
            i++;
            while (i < n && depth > 0) {
                var ch = sourceText.charAt(i++);
                if (ch == '"') {
                    while (i < n) {
                        var sc = sourceText.charAt(i++);
                        if (sc == '\\' && i < n) i++;
                        else if (sc == '"') break;
                    }
                } else if (ch == '(') depth++;
                else if (ch == ')') depth--;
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
