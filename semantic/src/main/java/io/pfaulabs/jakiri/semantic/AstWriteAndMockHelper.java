package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import lombok.experimental.UtilityClass;

/**
 * Pure AST helpers extracted from {@link AstExtractor} for field write classification,
 * mutable-container detection, reflective class/mock discovery, and {@code CompletableFuture.allOf}
 * join detection.
 */
@UtilityClass
final class AstWriteAndMockHelper {
    private static final Set<String> COLLECTION_MUTATORS = Set.of(
            "put", "putAll", "putIfAbsent", "add", "addAll", "set", "offer", "push",
            "clear", "remove", "removeAll", "retainAll", "replace",
            "lazySet", "setRelease", "setOpaque", "getAndSet", "append"
    );

    private static final Set<String> CACHE_MUTATORS = Set.of(
            "put", "putAll", "invalidate", "invalidateAll", "cleanUp"
    );

    static boolean isContainerMutatorName(String methodName) {
        return COLLECTION_MUTATORS.contains(methodName) || CACHE_MUTATORS.contains(methodName);
    }

    static boolean isContainerMutation(TypeMirror tm, String methodName, SymbolKeys symbols) {
        if (tm == null) {
            return false;
        }
        if (COLLECTION_MUTATORS.contains(methodName) && isMutableContainerType(tm, symbols)) {
            return true;
        }
        return CACHE_MUTATORS.contains(methodName) && isMutableCacheType(tm, symbols);
    }

    private static boolean isMutableContainerType(TypeMirror tm, SymbolKeys symbols) {
        var fq = symbols.erasedTypeName(tm);
        if (fq.equals("java.lang.StringBuilder")
                || fq.equals("java.lang.StringBuffer")
                || fq.startsWith("java.util.concurrent.atomic.")) {
            return true;
        }
        return symbols.isSubtypeOf(tm, "java.util.Collection")
                || symbols.isSubtypeOf(tm, "java.util.Map");
    }

    private static boolean isMutableCacheType(TypeMirror tm, SymbolKeys symbols) {
        return symbols.isSubtypeOf(tm, "com.google.common.cache.Cache")
                || symbols.isSubtypeOf(tm, "com.github.benmanes.caffeine.cache.Cache")
                || symbols.isSubtypeOf(tm, "com.github.benmanes.caffeine.cache.AsyncCache");
    }

    static String detectMockedType(
            String ownerFq,
            String methodName,
            List<? extends ExpressionTree> args,
            TreePath callPath,
            Trees trees,
            SymbolKeys symbols
    ) {
        if ((ownerFq.equals("org.mockito.Mockito") || ownerFq.equals("org.easymock.EasyMock"))
                && (methodName.equals("mock") || methodName.equals("spy") || methodName.equals("createMock"))
                && !args.isEmpty() && args.get(0) instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("class")) {
            var argPath = new TreePath(new TreePath(callPath, ms), ms.getExpression());
            return symbols.erasedTypeName(trees.getTypeMirror(argPath));
        }
        if (ownerFq.equals("java.lang.reflect.Proxy") && methodName.equals("newProxyInstance") && args.size() >= 2) {
            var found = new ArrayList<String>();
            new TreePathScanner<Void, Void>() {
                @Override
                public Void scan(Tree tree, Void p) {
                    if (!found.isEmpty()) return null;
                    return super.scan(tree, p);
                }

                @Override
                public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    if (node.getIdentifier().contentEquals("class")) {
                        var n = symbols.erasedTypeName(
                                trees.getTypeMirror(new TreePath(getCurrentPath(), node.getExpression())));
                        if (!n.isEmpty()) found.add(n);
                    }
                    return super.visitMemberSelect(node, p);
                }
            }.scan(new TreePath(callPath, args.get(1)), null);
            return found.isEmpty() ? null : found.get(0);
        }
        return null;
    }

    static String resolveRuntimeAnnotationArgFq(TreePath callPath, ExpressionTree arg, Trees trees) {
        if (!(trees.getTypeMirror(new TreePath(callPath, arg)) instanceof DeclaredType dt)
                || !(dt.asElement() instanceof TypeElement clsTe)
                || !clsTe.getQualifiedName().contentEquals("java.lang.Class")
                || dt.getTypeArguments().size() != 1
                || !(dt.getTypeArguments().get(0) instanceof DeclaredType adt)
                || !(adt.asElement() instanceof TypeElement annTe)
                || annTe.getKind() != ElementKind.ANNOTATION_TYPE) {
            return null;
        }
        var fq = annTe.getQualifiedName().toString();
        if (fq.isEmpty()) {
            return null;
        }
        for (var m : annTe.getAnnotationMirrors()) {
            if (m.getAnnotationType().asElement() instanceof TypeElement mte
                    && mte.getQualifiedName().contentEquals("java.lang.annotation.Retention")
                    && m.getElementValues().values().stream().anyMatch(
                            v -> v.getValue() instanceof VariableElement ve && ve.getSimpleName().contentEquals("RUNTIME"))) {
                return fq;
            }
        }
        return null;
    }

    static String detectReflectiveClassLiteral(String ownerFq, String methodName, List<? extends ExpressionTree> args) {
        if (ownerFq.equals("java.lang.Class") && methodName.equals("forName")
                && !args.isEmpty() && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof String s) {
            return s.replace('$', '.');
        }
        return null;
    }

    static boolean containsCompletableFutureAllOf(BlockTree body) {
        return new TreePredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && ms.getIdentifier().contentEquals("allOf")) {
                    var expr = ms.getExpression();
                    if ((expr instanceof IdentifierTree id && id.getName().contentEquals("CompletableFuture"))
                            || (expr instanceof MemberSelectTree ownerMs
                            && ownerMs.getIdentifier().contentEquals("CompletableFuture"))) {
                        return markFound();
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(body);
    }

    static boolean isAliasParameterAssign(TreePath lhsPath, Trees trees, SymbolKeys symbols) {
        var parent = lhsPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
        var rhsEl = trees.getElement(new TreePath(parent, at.getExpression()));
        if (!(rhsEl instanceof VariableElement ve) || ve.getKind() != ElementKind.PARAMETER) return false;
        var tm = ve.asType();
        return !tm.getKind().isPrimitive() && !symbols.erasedTypeName(tm).equals("java.lang.String");
    }

    static boolean isStatementResultUnused(TreePath path) {
        return path != null && path.getParentPath() != null
                && path.getParentPath().getLeaf() instanceof ExpressionStatementTree;
    }

    static boolean isAssignmentTarget(TreePath path) {
        var parent = path.getParentPath();
        return parent != null && parent.getLeaf() instanceof AssignmentTree at && at.getVariable() == path.getLeaf();
    }

    static boolean isCompoundOrUnaryWrite(TreePath path) {
        var parent = path.getParentPath();
        if (parent == null) return false;
        var leaf = parent.getLeaf();
        if (leaf instanceof CompoundAssignmentTree cat && cat.getVariable() == path.getLeaf()) return true;
        if (leaf instanceof UnaryTree ut && ut.getExpression() == path.getLeaf()) {
            return switch (ut.getKind()) {
                case POSTFIX_INCREMENT, POSTFIX_DECREMENT, PREFIX_INCREMENT, PREFIX_DECREMENT -> true;
                default -> false;
            };
        }
        return false;
    }

    static boolean isWriteStatementPure(TreePath lhsPath) {
        var parent = lhsPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
        return parent.getParentPath() != null
                && parent.getParentPath().getLeaf() instanceof ExpressionStatementTree
                && SourceLocator.isPureExpr(at.getExpression());
    }
}
