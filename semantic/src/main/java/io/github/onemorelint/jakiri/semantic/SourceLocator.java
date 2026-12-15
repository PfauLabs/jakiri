package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import io.github.onemorelint.jakiri.semantic.DirectiveScanner.LineTable;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.util.List;
import lombok.RequiredArgsConstructor;

/**
 * Computes source positions, declaration-name spans, statement ranges, and expression purity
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

    Pos treePos(Tree tree) {
        var start = positions.getStartPosition(cu, tree);
        var end = positions.getEndPosition(cu, tree);
        if (start < 0) {
            return new Pos(relPath, 0, 0, 1, 1, 1, 1);
        }
        if (end < start) {
            end = start;
        }
        return lineTable.posOf(relPath, (int) start, (int) end);
    }

    Pos namePos(Tree tree, String name) {
        var start = positions.getStartPosition(cu, tree);
        var end = positions.getEndPosition(cu, tree);
        if (start < 0) {
            return new Pos(relPath, 0, 0, 1, 1, 1, 1);
        }
        var s = (int) Math.min(start, sourceText.length());
        var e = (int) Math.min(Math.max(end, start), sourceText.length());
        if (name != null && !name.isEmpty() && !name.equals("<init>")) {
            var idx = findIdentifierInHeader(s, Math.min(e, s + 600), name);
            if (idx >= 0) {
                return lineTable.posOf(relPath, idx, idx + name.length());
            }
        }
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
        var n = Math.min(limit, sourceText.length());
        var i = start;
        var inLineComment = false;
        var inBlockComment = false;
        var inString = false;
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
            if (c == '@') {
                i = skipAnnotationHeader(i, n);
                continue;
            }
            if (c == '{' || c == ';') {
                break;
            }
            if (sourceText.startsWith(name, i)) {
                var leftOk = i == 0 || !Character.isJavaIdentifierPart(sourceText.charAt(i - 1));
                var after = i + name.length();
                var rightOk = after >= sourceText.length() || !Character.isJavaIdentifierPart(sourceText.charAt(after));
                if (leftOk && rightOk) {
                    return i;
                }
            }
            i++;
        }
        return -1;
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
            case NewClassTree nc -> {
                var id = nc.getIdentifier().toString();
                var knownPure = id.startsWith("ArrayList") || id.startsWith("HashMap")
                        || id.startsWith("LinkedHashMap") || id.startsWith("HashSet")
                        || id.startsWith("TreeMap") || id.startsWith("TreeSet")
                        || id.startsWith("AtomicReference") || id.startsWith("AtomicInteger")
                        || id.startsWith("AtomicLong") || id.startsWith("AtomicBoolean")
                        || id.startsWith("ConcurrentHashMap") || id.startsWith("StringBuilder");
                yield knownPure && areAllArgsPure(nc.getArguments());
            }
            default -> false;
        };
    }

    static boolean areAllArgsPure(List<? extends ExpressionTree> args) {
        for (var arg : args) {
            if (!isPureExpr(arg)) return false;
        }
        return true;
    }
}
