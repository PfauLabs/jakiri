package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.TypeElement;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Shared javac AST navigation, unwrapping, and expression-purity helpers.
 */
@UtilityClass
final class AstTrees {
    private static final Set<String> KNOWN_PURE_NEW_TYPES = Set.of(
            "ArrayList",
            "HashMap",
            "LinkedHashMap",
            "HashSet",
            "TreeMap",
            "TreeSet",
            "AtomicReference",
            "AtomicInteger",
            "AtomicLong",
            "AtomicBoolean",
            "ConcurrentHashMap",
            "StringBuilder");

    static ExpressionTree unwrapParens(ExpressionTree expr) {
        while (expr instanceof ParenthesizedTree pt) {
            expr = pt.getExpression();
        }
        return expr;
    }

    static TreePath unwrapParensPath(TreePath path) {
        var cur = path;
        while (cur.getLeaf() instanceof ParenthesizedTree pt) {
            cur = new TreePath(cur, pt.getExpression());
        }
        return cur;
    }

    static ExpressionTree unwrapParensAndCasts(ExpressionTree expr) {
        while (true) {
            if (expr instanceof ParenthesizedTree pt) {
                expr = pt.getExpression();
            } else if (expr instanceof TypeCastTree tc) {
                expr = tc.getExpression();
            } else {
                return expr;
            }
        }
    }

    static TreePath unwrapParensAndCastsPath(TreePath path) {
        var cur = path;
        while (true) {
            var leaf = cur.getLeaf();
            if (leaf instanceof ParenthesizedTree pt) {
                cur = new TreePath(cur, pt.getExpression());
            } else if (leaf instanceof TypeCastTree tc) {
                cur = new TreePath(cur, tc.getExpression());
            } else {
                return cur;
            }
        }
    }

    static String simpleCallName(MethodInvocationTree mi) {
        return switch (mi.getMethodSelect()) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> "";
        };
    }

    static @Nullable String simpleReceiverName(ExpressionTree expr) {
        return switch (unwrapParens(expr)) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> null;
        };
    }

    static @Nullable MethodTree enclosingMethod(TreePath path) {
        for (var p = path.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                return mt;
            }
        }
        return null;
    }

    static @Nullable TypeElement enclosingTypeElement(TreePath path, Trees trees) {
        for (var cur = path; cur != null; cur = cur.getParentPath()) {
            if (cur.getLeaf() instanceof ClassTree && trees.getElement(cur) instanceof TypeElement te) {
                return te;
            }
        }
        return null;
    }

    static boolean isSingleThrow(StatementTree stmt) {
        if (stmt instanceof ThrowTree) {
            return true;
        }
        return stmt instanceof BlockTree bt
                && bt.getStatements().size() == 1
                && bt.getStatements().get(0) instanceof ThrowTree;
    }

    static @Nullable String classLiteralType(MemberSelectTree ms, TreePath msPath, Trees trees, SymbolKeys symbols) {
        if (!ms.getIdentifier().contentEquals("class")) {
            return null;
        }
        var tm = trees.getTypeMirror(new TreePath(msPath, ms.getExpression()));
        if (tm == null) {
            return null;
        }
        var fq = symbols.erasedTypeName(tm);
        return fq.isEmpty() ? null : fq;
    }

    static boolean isEmptyCollectionOrOptionalFactory(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !mi.getArguments().isEmpty()
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var owner = simpleReceiverName(ms.getExpression());
        if (owner == null) {
            return false;
        }
        var m = ms.getIdentifier().toString();
        return (m.equals("of") && (owner.equals("List") || owner.equals("Set") || owner.equals("Map")))
                || (m.equals("empty")
                        && (owner.equals("Optional")
                                || owner.equals("OptionalInt")
                                || owner.equals("OptionalLong")
                                || owner.equals("OptionalDouble")))
                || (owner.equals("Collections")
                        && (m.equals("emptyList") || m.equals("emptyMap") || m.equals("emptySet")));
    }

    /** {@code load()}, {@code this.load()} or {@code super.load()}. */
    static boolean isCallOnThis(ExpressionTree select) {
        return select instanceof IdentifierTree
                || (select instanceof MemberSelectTree ms
                        && ms.getExpression() instanceof IdentifierTree receiver
                        && (receiver.getName().contentEquals("this")
                                || receiver.getName().contentEquals("super")));
    }

    static boolean isNullLiteral(ExpressionTree expr) {
        return unwrapParensAndCasts(expr).getKind() == Tree.Kind.NULL_LITERAL;
    }

    /** {@code ++} and {@code --} on either side. */
    static boolean isStep(UnaryTree unary) {
        return switch (unary.getKind()) {
            case POSTFIX_INCREMENT, POSTFIX_DECREMENT, PREFIX_INCREMENT, PREFIX_DECREMENT -> true;
            default -> false;
        };
    }

    static boolean isPureExpr(ExpressionTree expr) {
        return switch (expr) {
            case LiteralTree ignored -> true;
            case IdentifierTree ignored -> true;
            case MemberSelectTree ms -> isPureExpr(ms.getExpression());
            case ParenthesizedTree pt -> isPureExpr(pt.getExpression());
            case TypeCastTree tc -> isPureExpr(tc.getExpression());
            case BinaryTree bt -> isPureExpr(bt.getLeftOperand()) && isPureExpr(bt.getRightOperand());
            case UnaryTree ut -> !isStep(ut) && isPureExpr(ut.getExpression());
            case ConditionalExpressionTree ce ->
                isPureExpr(ce.getCondition())
                        && isPureExpr(ce.getTrueExpression())
                        && isPureExpr(ce.getFalseExpression());
            case NewClassTree nc ->
                nc.getClassBody() == null
                        && isKnownPureNewType(nc.getIdentifier())
                        && areAllArgsPure(nc.getArguments());
            default -> false;
        };
    }

    private static boolean isKnownPureNewType(ExpressionTree idTree) {
        Tree t = idTree;
        if (t instanceof ParameterizedTypeTree pt) {
            t = pt.getType();
        }
        return (t instanceof IdentifierTree || t instanceof MemberSelectTree)
                && KNOWN_PURE_NEW_TYPES.contains(SymbolKeys.simpleTreeName(t));
    }

    static boolean areAllArgsPure(List<? extends ExpressionTree> args) {
        for (var arg : args) {
            if (!isPureExpr(arg)) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("DataFlowIssue")
    static void scan(TreeScanner<Void, Void> scanner, @Nullable Tree tree) {
        scanner.scan(tree, null);
    }

    @SuppressWarnings("DataFlowIssue")
    static void scan(TreeScanner<Void, Void> scanner, @Nullable Iterable<? extends Tree> trees) {
        scanner.scan(trees, null);
    }

    @SuppressWarnings("DataFlowIssue")
    static void scan(TreePathScanner<Void, Void> scanner, TreePath path) {
        scanner.scan(path, null);
    }

    /**
     * Short-circuiting AST scanner that stops traversing as soon as a subclass calls {@link #markFound()}.
     */
    abstract static class PredicateScanner extends TreeScanner<Void, Void> {
        private boolean found;

        protected final Void markFound() {
            found = true;
            return null;
        }

        @Override
        public final Void scan(@Nullable Tree tree, Void p) {
            return found ? null : super.scan(tree, p);
        }

        final boolean matches(Tree root) {
            AstTrees.scan(this, root);
            return found;
        }

        final boolean matchesAny(Iterable<? extends Tree> roots) {
            for (var root : roots) {
                AstTrees.scan(this, root);
                if (found) {
                    return true;
                }
            }
            return false;
        }
    }
}
