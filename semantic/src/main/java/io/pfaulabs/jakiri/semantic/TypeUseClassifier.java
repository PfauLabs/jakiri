package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ConstantCaseLabelTree;
import com.sun.source.tree.DeconstructionPatternTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.PatternTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import lombok.RequiredArgsConstructor;

/** Tells mentions of a type or an enum constant that only compare a value with it from those that may produce one. */
@RequiredArgsConstructor
final class TypeUseClassifier {
    /** Generic types that hold or pass values of their type argument and never look into its class. */
    private static final List<String> PLAIN_GENERICS =
            List.of("java.", "com.google.common.", "io.reactivex.", "io.smallrye.mutiny.", "reactor.");

    private final Trees trees;
    private final SymbolKeys symbols;

    RefKind kindOfTypeName(TreePath path) {
        if (isTypeMatch(path)) {
            return RefKind.MATCH;
        }
        return isLibraryTypeArgument(path) ? RefKind.TYPE_ARGUMENT : RefKind.TYPE;
    }

    /**
     * {@code X.class} hands the class over to code that may create its values, with two exceptions: {@code new
     * EnumMap<>(X.class)} only sizes the map, and an annotation such as {@code @ExceptionHandler(X.class)} names an
     * exception to match.
     */
    RefKind kindOfClassLiteral(TreePath path, TypeElement type) {
        var parent = path.getParentPath();
        if (parent.getLeaf() instanceof NewClassTree creation
                && symbols.erasedTypeName(trees.getTypeMirror(new TreePath(parent, creation.getIdentifier())))
                        .equals("java.util.EnumMap")) {
            return RefKind.TYPE;
        }
        for (var cur = parent; cur != null && cur.getLeaf() instanceof ExpressionTree; cur = cur.getParentPath()) {
            if (cur.getLeaf() instanceof AnnotationTree) {
                return symbols.isSubtypeOf(type.asType(), "java.lang.Throwable")
                        ? RefKind.MATCH
                        : RefKind.CLASS_LITERAL;
            }
        }
        return RefKind.CLASS_LITERAL;
    }

    /** The components a pattern such as {@code Point(var x, _)} binds or matches. */
    List<RecordComponentElement> componentsNamedBy(DeconstructionPatternTree node, TreePath path) {
        var named = new ArrayList<RecordComponentElement>();
        if (trees.getTypeMirror(new TreePath(path, node.getDeconstructor())) instanceof DeclaredType type
                && type.asElement() instanceof TypeElement record) {
            var components = record.getRecordComponents();
            var patterns = node.getNestedPatterns();
            for (var i = 0; i < Math.min(components.size(), patterns.size()); i++) {
                // `_` is a preview API in Java 21, so it is told by its name
                if (!patterns.get(i).getKind().name().equals("ANY_PATTERN")) {
                    named.add(components.get(i));
                }
            }
        }
        return named;
    }

    private boolean isLibraryTypeArgument(TreePath path) {
        for (var cur = path; cur.getParentPath() != null; cur = cur.getParentPath()) {
            var parent = cur.getParentPath();
            if (parent.getLeaf() instanceof ParameterizedTypeTree generic) {
                if (generic.getType() != cur.getLeaf()
                        && trees.getElement(new TreePath(parent, generic.getType())) instanceof TypeElement te
                        && trees.getTree(te) == null
                        && PLAIN_GENERICS.stream()
                                .noneMatch(te.getQualifiedName().toString()::startsWith)) {
                    return true;
                }
            } else if (!(parent.getLeaf() instanceof MemberSelectTree)) {
                return false;
            }
        }
        return false;
    }

    /** Whether the enum constant at {@code path} is only compared with a value there. */
    static boolean isConstantComparison(TreePath path) {
        var cur = path;
        var parent = cur.getParentPath();
        while (parent != null && parent.getLeaf() instanceof ParenthesizedTree) {
            cur = parent;
            parent = cur.getParentPath();
        }
        if (parent == null) {
            return false;
        }
        return switch (parent.getLeaf()) {
            case ConstantCaseLabelTree ignored -> true;
            case BinaryTree binary -> ConstantFlowAnalyzer.isEquality(binary);
            // `MODE.equals(x)`: the select is the callee, its parent the call.
            case MemberSelectTree select ->
                select.getIdentifier().contentEquals("equals")
                        && parent.getParentPath() != null
                        && parent.getParentPath().getLeaf() instanceof MethodInvocationTree;
            case MethodInvocationTree call ->
                AstTrees.simpleCallName(call).equals("equals") && call.getMethodSelect() != cur.getLeaf();
            default -> false;
        };
    }

    /** Whether the type named at {@code path} is only matched there: {@code instanceof}, a pattern or a catch. */
    private static boolean isTypeMatch(TreePath path) {
        var cur = path;
        while (cur.getParentPath() != null) {
            var child = cur.getLeaf();
            cur = cur.getParentPath();
            switch (cur.getLeaf()) {
                case MemberSelectTree select when select.getExpression() != child -> {}
                case ParameterizedTypeTree generic when generic.getType() == child -> {}
                case UnionTypeTree ignored -> {}
                case VariableTree variable
                when variable.getType() == child -> {
                    var holder = cur.getParentPath().getLeaf();
                    return holder instanceof PatternTree || holder instanceof CatchTree;
                }
                case InstanceOfTree test -> {
                    return test.getType() == child;
                }
                case PatternTree ignored -> {
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }
}
