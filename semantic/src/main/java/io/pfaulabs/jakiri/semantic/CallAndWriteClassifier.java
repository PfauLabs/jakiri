package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Pure AST helpers for field write classification, mutable-container mutation detection,
 * and reflective class/mock/annotation discovery in {@link AstExtractor}.
 */
@UtilityClass
final class CallAndWriteClassifier {
    private static final Set<String> COLLECTION_MUTATORS = Set.of(
            "put",
            "putAll",
            "putIfAbsent",
            "add",
            "addAll",
            "set",
            "offer",
            "push",
            "clear",
            "remove",
            "removeAll",
            "retainAll",
            "replace",
            "lazySet",
            "setRelease",
            "setOpaque",
            "getAndSet",
            "append");

    private static final Set<String> CACHE_MUTATORS = Set.of("put", "putAll", "invalidate", "invalidateAll", "cleanUp");

    private static final Set<String> REFLECTIVE_ANNOTATION_QUERY_METHODS = Set.of(
            "isAnnotationPresent",
            "getAnnotation",
            "getDeclaredAnnotation",
            "getAnnotationsByType",
            "getDeclaredAnnotationsByType");

    static @Nullable RefFact detectContainerMutation(
            MethodInvocationTree node,
            TreePath callPath,
            String methodName,
            @Nullable String fromDeclKey,
            Pos pos,
            SourceLocator locator,
            Trees trees,
            SymbolKeys symbols) {
        if (!(node.getMethodSelect() instanceof MemberSelectTree ms)) {
            return null;
        }
        var recvPath = new TreePath(new TreePath(callPath, ms), ms.getExpression());
        var ve = resolveUnusedContainerMutationField(callPath, recvPath, methodName, trees, symbols);
        if (ve == null) {
            return null;
        }
        var fk = symbols.symbolKey(ve);
        if (fk == null) {
            return null;
        }
        return new RefFact(
                fromDeclKey,
                fk,
                SymbolKeys.enclosingTypeFq(ve),
                RefKind.MUTATE_COLLECTION,
                pos,
                locator.enclosingStatementPos(callPath),
                AstTrees.areAllArgsPure(node.getArguments()));
    }

    static @Nullable RefFact detectReflectiveAnnotationQuery(
            MethodInvocationTree node,
            TreePath callPath,
            ExecutableElement ee,
            String ownerFq,
            String methodName,
            @Nullable String fromDeclKey,
            Pos pos,
            Trees trees,
            SymbolKeys symbols) {
        var args = node.getArguments();
        if (args.size() != 1
                || !REFLECTIVE_ANNOTATION_QUERY_METHODS.contains(methodName)
                || !(ee.getEnclosingElement() instanceof TypeElement ownerTe)
                || !symbols.isSubtypeOf(ownerTe.asType(), "java.lang.reflect.AnnotatedElement")) {
            return null;
        }
        var annFq = resolveRuntimeAnnotationArgFq(callPath, args.get(0), trees);
        if (annFq == null) {
            return null;
        }
        var recvFq = node.getMethodSelect() instanceof MemberSelectTree ms
                ? symbols.erasedTypeName(
                        trees.getTypeMirror(new TreePath(new TreePath(callPath, ms), ms.getExpression())))
                : "";
        var kind = "java.lang.Class".equals(recvFq.isEmpty() ? ownerFq : recvFq)
                ? RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY
                : RefKind.REFLECTIVE_ANNOTATION_QUERY;
        return new RefFact(fromDeclKey, annFq, annFq, kind, pos, null, false);
    }

    private static @Nullable VariableElement resolveUnusedContainerMutationField(
            TreePath callPath, TreePath recvPath, String methodName, Trees trees, SymbolKeys symbols) {
        if (!isContainerMutatorName(methodName) || !isStatementResultUnused(callPath)) {
            return null;
        }
        return trees.getElement(recvPath) instanceof VariableElement ve
                        && ve.getKind() == ElementKind.FIELD
                        && isContainerMutation(ve.asType(), methodName, symbols)
                ? ve
                : null;
    }

    private static boolean isContainerMutatorName(String methodName) {
        return COLLECTION_MUTATORS.contains(methodName) || CACHE_MUTATORS.contains(methodName);
    }

    private static boolean isContainerMutation(TypeMirror tm, String methodName, SymbolKeys symbols) {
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
        return symbols.isSubtypeOf(tm, "java.util.Collection") || symbols.isSubtypeOf(tm, "java.util.Map");
    }

    private static boolean isMutableCacheType(TypeMirror tm, SymbolKeys symbols) {
        return symbols.isSubtypeOf(tm, "com.google.common.cache.Cache")
                || symbols.isSubtypeOf(tm, "com.github.benmanes.caffeine.cache.Cache")
                || symbols.isSubtypeOf(tm, "com.github.benmanes.caffeine.cache.AsyncCache");
    }

    static @Nullable String detectMockedType(
            String ownerFq,
            String methodName,
            List<? extends ExpressionTree> args,
            TreePath callPath,
            Trees trees,
            SymbolKeys symbols) {
        if ((ownerFq.equals("org.mockito.Mockito") || ownerFq.equals("org.easymock.EasyMock"))
                && (methodName.equals("mock") || methodName.equals("spy") || methodName.equals("createMock"))
                && !args.isEmpty()
                && args.get(0) instanceof MemberSelectTree ms) {
            return AstTrees.classLiteralType(ms, new TreePath(callPath, ms), trees, symbols);
        }
        if (ownerFq.equals("java.lang.reflect.Proxy") && methodName.equals("newProxyInstance") && args.size() >= 2) {
            var found = new @Nullable String[1];
            new TreePathScanner<Void, Void>() {
                @Override
                public Void scan(Tree tree, Void p) {
                    return found[0] != null ? null : super.scan(tree, null);
                }

                @Override
                public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    var fq = AstTrees.classLiteralType(node, getCurrentPath(), trees, symbols);
                    if (fq != null) {
                        found[0] = fq;
                        return null;
                    }
                    return super.visitMemberSelect(node, null);
                }
            }.scan(new TreePath(callPath, args.get(1)), null);
            return found[0];
        }
        return null;
    }

    static @Nullable String resolveRuntimeAnnotationArgFq(TreePath callPath, ExpressionTree arg, Trees trees) {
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
                    && m.getElementValues().values().stream()
                            .anyMatch(v -> v.getValue() instanceof VariableElement ve
                                    && ve.getSimpleName().contentEquals("RUNTIME"))) {
                return fq;
            }
        }
        return null;
    }

    static @Nullable String detectReflectiveClassLiteral(
            String ownerFq, String methodName, List<? extends ExpressionTree> args) {
        if (ownerFq.equals("java.lang.Class")
                && methodName.equals("forName")
                && !args.isEmpty()
                && args.get(0) instanceof LiteralTree lt
                && lt.getValue() instanceof String s) {
            return s.replace('$', '.');
        }
        return null;
    }

    static boolean isIgnoredRefNode(TreePath path, Tree node, Trees trees, SymbolKeys symbols) {
        if (node instanceof IdentifierTree id
                && (id.getName().contentEquals("this") || id.getName().contentEquals("super"))) {
            return true;
        }
        var parent = path.getParentPath() != null ? path.getParentPath().getLeaf() : null;
        if (parent instanceof ImportTree || parent instanceof PackageTree) {
            return true;
        }
        if (parent instanceof MethodInvocationTree mi && mi.getMethodSelect() == node) {
            return true;
        }
        if (parent instanceof MemberSelectTree ms && ms.getExpression() == node) {
            var gpPath = path.getParentPath().getParentPath();
            if (gpPath != null && gpPath.getLeaf() instanceof MethodInvocationTree mi && mi.getMethodSelect() == ms) {
                return resolveUnusedContainerMutationField(
                                gpPath, path, ms.getIdentifier().toString(), trees, symbols)
                        != null;
            }
        }
        return false;
    }

    static List<RefFact> classifyFieldAccess(
            TreePath path,
            @Nullable String fromDeclKey,
            String key,
            String ownerFq,
            Pos pos,
            @Nullable Pos stmtPos,
            Trees trees,
            SymbolKeys symbols) {
        if (isAssignmentTarget(path)) {
            var kind = isAliasParameterAssign(path, trees, symbols) ? RefKind.ALIAS_WRITE : RefKind.WRITE;
            return List.of(new RefFact(fromDeclKey, key, ownerFq, kind, pos, stmtPos, isWriteStatementPure(path)));
        }
        if (isCompoundOrUnaryWrite(path)) {
            return List.of(
                    new RefFact(fromDeclKey, key, ownerFq, RefKind.WRITE, pos, stmtPos, false),
                    new RefFact(fromDeclKey, key, ownerFq, RefKind.READ, pos, null, false));
        }
        return List.of(new RefFact(fromDeclKey, key, ownerFq, RefKind.READ, pos, null, false));
    }

    private static boolean isAliasParameterAssign(TreePath lhsPath, Trees trees, SymbolKeys symbols) {
        var parent = lhsPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
        var rhsPath = AstTrees.unwrapParensPath(new TreePath(parent, at.getExpression()));
        if (!(trees.getElement(rhsPath) instanceof VariableElement ve) || ve.getKind() != ElementKind.PARAMETER) {
            return false;
        }
        var tm = ve.asType();
        return !tm.getKind().isPrimitive() && !symbols.erasedTypeName(tm).equals("java.lang.String");
    }

    private static boolean isStatementResultUnused(TreePath path) {
        return path != null
                && path.getParentPath() != null
                && path.getParentPath().getLeaf() instanceof ExpressionStatementTree;
    }

    private static boolean isAssignmentTarget(TreePath path) {
        var parent = path.getParentPath();
        return parent != null && parent.getLeaf() instanceof AssignmentTree at && at.getVariable() == path.getLeaf();
    }

    private static boolean isCompoundOrUnaryWrite(TreePath path) {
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

    private static boolean isWriteStatementPure(TreePath lhsPath) {
        var parent = lhsPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
        return parent.getParentPath() != null
                && parent.getParentPath().getLeaf() instanceof ExpressionStatementTree
                && AstTrees.isPureExpr(at.getExpression());
    }
}
