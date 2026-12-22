package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Finds the types whose values an expression uses as a whole, so that any of their properties may matter without being
 * read by name: printed, compared, hashed, or handed to code that takes an {@code Object} or any {@code T}.
 */
@RequiredArgsConstructor
final class WholeValueAnalyzer {
    /** JDK types that hold or pass their elements on and never look into them. */
    private static final Set<String> PLAIN_HOLDERS = Set.of(
            "java.lang.Iterable",
            "java.lang.ScopedValue",
            "java.lang.ThreadLocal",
            "java.util.ArrayDeque",
            "java.util.ArrayList",
            "java.util.Arrays",
            "java.util.Collection",
            "java.util.Collections",
            "java.util.Deque",
            "java.util.Iterator",
            "java.util.LinkedList",
            "java.util.List",
            "java.util.ListIterator",
            "java.util.Optional",
            "java.util.PriorityQueue",
            "java.util.Queue",
            "java.util.Vector");

    private static final List<String> PLAIN_HOLDER_PACKAGES =
            List.of("java.util.concurrent.", "java.util.function.", "java.util.stream.");
    private static final Set<String> COMPARING_METHODS =
            Set.of("contains", "containsAll", "equals", "hashCode", "indexOf", "lastIndexOf", "remove", "removeAll");
    private static final Set<String> HASHING_METHODS =
            Set.of("distinct", "groupingBy", "groupingByConcurrent", "toSet", "toUnmodifiableSet");
    private static final Set<String> MAP_COLLECTORS = Set.of("toConcurrentMap", "toMap", "toUnmodifiableMap");
    private static final Set<String> NULL_CHECKS =
            Set.of("isNull", "nonNull", "requireNonNull", "requireNonNullElse", "requireNonNullElseGet");

    private final Trees trees;
    private final SymbolKeys symbols;

    void collectFromCall(
            ExecutableElement callee,
            List<? extends ExpressionTree> args,
            TreePath callPath,
            @Nullable Tree select,
            Set<String> used) {
        var owner = SymbolKeys.enclosingTypeFq(callee);
        var name = callee.getSimpleName().toString();
        if (select instanceof MemberSelectTree ms
                && (isObjectMethod(callee) || HASHING_METHODS.contains(name) || COMPARING_METHODS.contains(name))) {
            collectTypes(trees.getTypeMirror(new TreePath(new TreePath(callPath, ms), ms.getExpression())), used);
        }
        if (HASHING_METHODS.contains(name) && callPath.getLeaf() instanceof MethodInvocationTree) {
            collectTypes(trees.getTypeMirror(callPath), used);
        }
        if (MAP_COLLECTORS.contains(name)) {
            collectHashed(trees.getTypeMirror(callPath), used);
        }
        if (owner.equals("java.util.Objects") && NULL_CHECKS.contains(name)) {
            return;
        }
        var holdsAnything = holdsAnything(callPath, select);
        if (isPlainHolder(owner) && !COMPARING_METHODS.contains(name) && !holdsAnything) {
            return;
        }
        var params = callee.getParameters();
        for (var i = 0; i < args.size() && !params.isEmpty(); i++) {
            var param = params.get(Math.min(i, params.size() - 1)).asType();
            // The value of a map may be any object; its key is hashed.
            var isMapValue = i > 0 && !holdsAnything && owner.startsWith("java.util.") && owner.endsWith("Map");
            if (!isMapValue && takesAnything(param)) {
                collectFrom(new TreePath(callPath, args.get(i)), used);
            }
        }
    }

    /** The value assigned to, or returned as, an {@code Object}. */
    void collectAssigned(@Nullable TypeMirror target, TreePath value, Set<String> used) {
        if (target != null && takesAnything(target)) {
            collectFrom(value, used);
        }
    }

    /** {@code cond ? a : b} given to an {@code Object} is an {@code Object} itself, so each arm tells its own type. */
    private void collectFrom(TreePath rawPath, Set<String> used) {
        var path = AstTrees.unwrapParensPath(rawPath);
        if (path.getLeaf() instanceof ConditionalExpressionTree choice) {
            collectFrom(new TreePath(path, choice.getTrueExpression()), used);
            collectFrom(new TreePath(path, choice.getFalseExpression()), used);
        } else {
            collectTypes(trees.getTypeMirror(path), used);
        }
    }

    /** The operands of a string concatenation. */
    void collectConcatenated(BinaryTree node, TreePath path, Set<String> used) {
        if (node.getKind() != Tree.Kind.PLUS || !isString(trees.getTypeMirror(path))) {
            return;
        }
        collectTypes(trees.getTypeMirror(new TreePath(path, node.getLeftOperand())), used);
        collectTypes(trees.getTypeMirror(new TreePath(path, node.getRightOperand())), used);
    }

    void collectConcatenated(CompoundAssignmentTree node, TreePath path, Set<String> used) {
        if (node.getKind() != Tree.Kind.PLUS_ASSIGNMENT || !isString(trees.getTypeMirror(path))) {
            return;
        }
        collectTypes(trees.getTypeMirror(new TreePath(path, node.getExpression())), used);
    }

    /** Elements of a {@code Set} and keys of a {@code Map} are hashed or compared as a whole. */
    void collectHashed(@Nullable TypeMirror type, Set<String> used) {
        if (!(type instanceof DeclaredType declared)
                || declared.getTypeArguments().isEmpty()) {
            return;
        }
        if (symbols.isSubtypeOf(declared, "java.util.Set") || symbols.isSubtypeOf(declared, "java.util.Map")) {
            collectTypes(declared.getTypeArguments().getFirst(), used);
        }
        for (var argument : declared.getTypeArguments()) {
            collectHashed(argument, used);
        }
    }

    /** The call fills a {@code List<Object>} or a {@code Map<String, Object>}, whose readers are unknown. */
    private boolean holdsAnything(TreePath callPath, @Nullable Tree select) {
        var receiver = select instanceof MemberSelectTree ms
                ? trees.getTypeMirror(new TreePath(new TreePath(callPath, ms), ms.getExpression()))
                : null;
        return hasObjectArgument(receiver) || hasObjectArgument(trees.getTypeMirror(callPath));
    }

    boolean hasObjectArgument(@Nullable TypeMirror type) {
        if (type instanceof DeclaredType declared) {
            for (var argument : declared.getTypeArguments()) {
                if (symbols.erasedTypeName(argument).equals("java.lang.Object")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isPlainHolder(String owner) {
        return PLAIN_HOLDERS.contains(owner) || PLAIN_HOLDER_PACKAGES.stream().anyMatch(owner::startsWith);
    }

    private static boolean isObjectMethod(ExecutableElement callee) {
        return switch (callee.getSimpleName().toString()) {
            case "toString", "hashCode" -> callee.getParameters().isEmpty();
            case "equals" -> callee.getParameters().size() == 1;
            default -> false;
        };
    }

    private boolean takesAnything(TypeMirror param) {
        var type = param instanceof ArrayType array ? array.getComponentType() : param;
        return type.getKind() == TypeKind.TYPEVAR
                || symbols.erasedTypeName(type).equals("java.lang.Object")
                || symbols.erasedTypeName(type).equals("java.lang.Record");
    }

    private boolean isString(@Nullable TypeMirror type) {
        return type != null && symbols.erasedTypeName(type).equals("java.lang.String");
    }

    private static void collectTypes(@Nullable TypeMirror type, Set<String> out) {
        if (type instanceof ArrayType array) {
            collectTypes(array.getComponentType(), out);
        } else if (type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement te) {
            var fq = te.getQualifiedName().toString();
            if (!fq.isEmpty() && !fq.startsWith("java.")) {
                out.add(fq);
            }
            for (var argument : declared.getTypeArguments()) {
                collectTypes(argument, out);
            }
        }
    }
}
