package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.BoundMethodArg;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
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
        var kind = (recvFq.isEmpty() ? ownerFq : recvFq).equals("java.lang.Class")
                ? RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY
                : RefKind.REFLECTIVE_ANNOTATION_QUERY;
        return new RefFact(fromDeclKey, annFq, annFq, kind, pos, null, false);
    }

    static @Nullable RefFact detectReflectiveFieldAccess(
            MethodInvocationTree node,
            TreePath callPath,
            String ownerFq,
            String methodName,
            @Nullable String fromDeclKey,
            Pos pos,
            Trees trees,
            SymbolKeys symbols) {
        var args = node.getArguments();
        TreePath classExprPath;
        ExpressionTree fieldNameExpr;
        var kind = RefKind.READ;
        if (ownerFq.equals("java.lang.invoke.MethodHandles.Lookup") && args.size() == 3) {
            if (methodName.equals("findSetter") || methodName.equals("findStaticSetter")) {
                kind = RefKind.WRITE;
            } else if (!methodName.equals("findVarHandle")
                    && !methodName.equals("findStaticVarHandle")
                    && !methodName.equals("findGetter")
                    && !methodName.equals("findStaticGetter")) {
                return null;
            }
            classExprPath = new TreePath(callPath, args.get(0));
            fieldNameExpr = args.get(1);
        } else if (ownerFq.equals("java.lang.invoke.ConstantBootstraps")
                && args.size() == 5
                && (methodName.equals("fieldVarHandle") || methodName.equals("staticFieldVarHandle"))) {
            classExprPath = new TreePath(callPath, args.get(3));
            fieldNameExpr = args.get(1);
        } else if ((ownerFq.equals("java.util.concurrent.atomic.AtomicIntegerFieldUpdater")
                        || ownerFq.equals("java.util.concurrent.atomic.AtomicLongFieldUpdater"))
                && methodName.equals("newUpdater")
                && args.size() == 2) {
            classExprPath = new TreePath(callPath, args.get(0));
            fieldNameExpr = args.get(1);
        } else if (ownerFq.equals("java.util.concurrent.atomic.AtomicReferenceFieldUpdater")
                && methodName.equals("newUpdater")
                && args.size() == 3) {
            classExprPath = new TreePath(callPath, args.get(0));
            fieldNameExpr = args.get(2);
        } else if (ownerFq.equals("java.lang.Class")
                && args.size() == 1
                && (methodName.equals("getField") || methodName.equals("getDeclaredField"))
                && node.getMethodSelect() instanceof MemberSelectTree ms) {
            classExprPath = new TreePath(new TreePath(callPath, ms), ms.getExpression());
            fieldNameExpr = args.get(0);
        } else {
            return null;
        }
        var fieldName = extractStringLiteral(fieldNameExpr);
        if (fieldName == null || fieldName.isEmpty()) {
            return null;
        }
        var targetType = resolveClassLiteralTypeElement(AstTrees.unwrapParensPath(classExprPath), trees);
        if (targetType == null) {
            return null;
        }
        var ve = findDeclaredOrInheritedField(targetType, fieldName);
        if (ve == null) {
            return null;
        }
        return new RefFact(fromDeclKey, symbols.memberKey(ve), SymbolKeys.enclosingTypeFq(ve), kind, pos, null, false);
    }

    private static @Nullable String extractStringLiteral(ExpressionTree expr) {
        return AstTrees.unwrapParens(expr) instanceof LiteralTree lt && lt.getValue() instanceof String s ? s : null;
    }

    private static @Nullable TypeElement resolveClassLiteralTypeElement(TreePath exprPath, Trees trees) {
        if (!(exprPath.getLeaf() instanceof MemberSelectTree ms)
                || !ms.getIdentifier().contentEquals("class")) {
            return null;
        }
        var tm = trees.getTypeMirror(new TreePath(exprPath, ms.getExpression()));
        return tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te ? te : null;
    }

    private static @Nullable VariableElement findDeclaredOrInheritedField(TypeElement start, String fieldName) {
        var visited = new TreeSet<String>();
        var interfaces = new ArrayDeque<TypeElement>();
        TypeElement cur = start;
        while (cur != null) {
            if (!visited.add(cur.getQualifiedName().toString())) {
                break;
            }
            var found = findDirectField(cur, fieldName);
            if (found != null) {
                return found;
            }
            enqueueSuperInterfaces(cur, interfaces);
            cur = cur.getSuperclass() instanceof DeclaredType dt && dt.asElement() instanceof TypeElement ste
                    ? ste
                    : null;
        }
        while (!interfaces.isEmpty()) {
            var iface = interfaces.poll();
            if (!visited.add(iface.getQualifiedName().toString())) {
                continue;
            }
            var found = findDirectField(iface, fieldName);
            if (found != null) {
                return found;
            }
            enqueueSuperInterfaces(iface, interfaces);
        }
        return null;
    }

    private static @Nullable VariableElement findDirectField(TypeElement owner, String fieldName) {
        for (var member : owner.getEnclosedElements()) {
            if (member instanceof VariableElement ve
                    && ve.getKind() == ElementKind.FIELD
                    && ve.getSimpleName().contentEquals(fieldName)) {
                return ve;
            }
        }
        return null;
    }

    private static void enqueueSuperInterfaces(TypeElement type, Deque<TypeElement> queue) {
        for (var iface : type.getInterfaces()) {
            if (iface instanceof DeclaredType dt && dt.asElement() instanceof TypeElement ite) {
                queue.add(ite);
            }
        }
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
            AstTrees.scan(
                    new TreePathScanner<Void, Void>() {
                        @Override
                        public Void scan(@Nullable Tree tree, Void p) {
                            return found[0] != null ? null : super.scan(tree, p);
                        }

                        @Override
                        public Void visitMemberSelect(MemberSelectTree node, Void p) {
                            var fq = AstTrees.classLiteralType(node, getCurrentPath(), trees, symbols);
                            if (fq != null) {
                                found[0] = fq;
                                return null;
                            }
                            return super.visitMemberSelect(node, p);
                        }
                    },
                    new TreePath(callPath, args.get(1)));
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
        var readRef = new RefFact(fromDeclKey, key, ownerFq, RefKind.READ, pos, null, false);
        if (isCompoundOrUnaryWrite(path)) {
            return List.of(new RefFact(fromDeclKey, key, ownerFq, RefKind.WRITE, pos, stmtPos, false), readRef);
        }
        return List.of(readRef);
    }

    private static boolean isAliasParameterAssign(TreePath lhsPath, Trees trees, SymbolKeys symbols) {
        var parent = lhsPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
        var rhsPath = unwrapAliasRhs(new TreePath(parent, at.getExpression()), trees);
        if (!(trees.getElement(rhsPath) instanceof VariableElement ve) || ve.getKind() != ElementKind.PARAMETER) {
            return false;
        }
        var tm = ve.asType();
        return !tm.getKind().isPrimitive() && !symbols.erasedTypeName(tm).equals("java.lang.String");
    }

    private static TreePath unwrapAliasRhs(TreePath path, Trees trees) {
        var cur = path;
        while (true) {
            var leaf = cur.getLeaf();
            if (leaf instanceof ParenthesizedTree pt) {
                cur = new TreePath(cur, pt.getExpression());
            } else if (leaf instanceof TypeCastTree tc) {
                cur = new TreePath(cur, tc.getExpression());
            } else if (leaf instanceof MethodInvocationTree mi
                    && !mi.getArguments().isEmpty()
                    && trees.getElement(cur) instanceof ExecutableElement ee
                    && isIdentityNullCheckCall(
                            SymbolKeys.enclosingTypeFq(ee), ee.getSimpleName().toString())) {
                cur = new TreePath(cur, mi.getArguments().get(0));
            } else {
                return cur;
            }
        }
    }

    private static boolean isIdentityNullCheckCall(String ownerFq, String methodName) {
        return switch (ownerFq) {
            case "java.util.Objects" ->
                methodName.equals("requireNonNull")
                        || methodName.equals("requireNonNullElse")
                        || methodName.equals("requireNonNullElseGet");
            case "com.google.common.base.Preconditions" -> methodName.equals("checkNotNull");
            case "org.apache.commons.lang3.Validate" -> methodName.equals("notNull");
            default -> false;
        };
    }

    private static boolean isStatementResultUnused(TreePath path) {
        return path.getParentPath() != null && path.getParentPath().getLeaf() instanceof ExpressionStatementTree;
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

    /**
     * Classifies constructor arguments that are bound instance method references ({@code link::send})
     * or pure forwarding lambdas ({@code b -> link.send(b)}), returning empty unless at least two
     * arguments are bound to an instance method.
     */
    static List<BoundMethodArg> classifyBoundMethodArgs(
            List<? extends ExpressionTree> args, TreePath callPath, Trees trees, SymbolKeys symbols) {
        if (args.size() < 2) {
            return List.of();
        }
        List<BoundMethodArg> found = null;
        for (var i = 0; i < args.size(); i++) {
            var argPath = AstTrees.unwrapParensPath(new TreePath(callPath, args.get(i)));
            var classified = classifyBoundMethodArg(i, argPath, trees, symbols);
            if (classified != null) {
                if (found == null) found = new ArrayList<>();
                found.add(classified);
            }
        }
        return found == null || found.size() < 2 ? List.of() : found;
    }

    private static @Nullable BoundMethodArg classifyBoundMethodArg(
            int paramIndex, TreePath argPath, Trees trees, SymbolKeys symbols) {
        var leaf = argPath.getLeaf();
        if (leaf instanceof MemberReferenceTree mr) {
            return classifyBoundMemberRef(paramIndex, mr, argPath, trees, symbols);
        }
        if (leaf instanceof LambdaExpressionTree lambda) {
            return classifyForwardingLambda(paramIndex, lambda, argPath, trees, symbols);
        }
        return null;
    }

    private static @Nullable BoundMethodArg classifyBoundMemberRef(
            int paramIndex, MemberReferenceTree mr, TreePath mrPath, Trees trees, SymbolKeys symbols) {
        if (mr.getMode() == MemberReferenceTree.ReferenceMode.NEW) {
            return null;
        }
        if (!(trees.getElement(mrPath) instanceof ExecutableElement methodEl)
                || methodEl.getModifiers().contains(Modifier.STATIC)
                || methodEl.getModifiers().contains(Modifier.PRIVATE)) {
            return null;
        }
        var qualPath = AstTrees.unwrapParensPath(new TreePath(mrPath, mr.getQualifierExpression()));
        var receiver = resolveInstanceReceiver(qualPath, trees, symbols);
        if (receiver == null) {
            return null;
        }
        return new BoundMethodArg(
                paramIndex,
                receiver.key(),
                receiver.typeFq(),
                methodEl.getSimpleName().toString());
    }

    private static @Nullable BoundMethodArg classifyForwardingLambda(
            int paramIndex, LambdaExpressionTree lambda, TreePath lambdaPath, Trees trees, SymbolKeys symbols) {
        var bodyPath = unwrapSingleExprLambdaBody(lambda, lambdaPath);
        if (bodyPath == null || !(bodyPath.getLeaf() instanceof MethodInvocationTree mi)) {
            return null;
        }
        if (!(trees.getElement(bodyPath) instanceof ExecutableElement methodEl)
                || methodEl.getModifiers().contains(Modifier.STATIC)
                || methodEl.getModifiers().contains(Modifier.PRIVATE)) {
            return null;
        }
        var lambdaParams = lambda.getParameters();
        var miArgs = mi.getArguments();
        if (lambdaParams.size() != miArgs.size()) {
            return null;
        }
        for (var i = 0; i < lambdaParams.size(); i++) {
            var paramEl = trees.getElement(new TreePath(lambdaPath, lambdaParams.get(i)));
            var argPath = AstTrees.unwrapParensPath(new TreePath(bodyPath, miArgs.get(i)));
            if (paramEl == null
                    || !(argPath.getLeaf() instanceof IdentifierTree)
                    || !paramEl.equals(trees.getElement(argPath))) {
                return null;
            }
        }
        var select = mi.getMethodSelect();
        ReceiverInfo receiver;
        if (select instanceof MemberSelectTree ms) {
            var selectPath = new TreePath(bodyPath, ms);
            var qualPath = AstTrees.unwrapParensPath(new TreePath(selectPath, ms.getExpression()));
            receiver = resolveInstanceReceiver(qualPath, trees, symbols);
        } else if (select instanceof IdentifierTree) {
            var enclosingFq = enclosingTypeFq(lambdaPath, trees);
            receiver = enclosingFq != null ? new ReceiverInfo("this", enclosingFq) : null;
        } else {
            return null;
        }
        if (receiver == null) {
            return null;
        }
        return new BoundMethodArg(
                paramIndex,
                receiver.key(),
                receiver.typeFq(),
                methodEl.getSimpleName().toString());
    }

    private static @Nullable TreePath unwrapSingleExprLambdaBody(LambdaExpressionTree lambda, TreePath lambdaPath) {
        var body = lambda.getBody();
        var bodyPath = new TreePath(lambdaPath, body);
        if (body instanceof ExpressionTree) {
            return AstTrees.unwrapParensPath(bodyPath);
        }
        if (body instanceof BlockTree block && block.getStatements().size() == 1) {
            var stmt = block.getStatements().getFirst();
            var stmtPath = new TreePath(bodyPath, stmt);
            if (stmt instanceof ReturnTree rt && rt.getExpression() != null) {
                return AstTrees.unwrapParensPath(new TreePath(stmtPath, rt.getExpression()));
            }
            if (stmt instanceof ExpressionStatementTree est) {
                return AstTrees.unwrapParensPath(new TreePath(stmtPath, est.getExpression()));
            }
        }
        return null;
    }

    private record ReceiverInfo(String key, String typeFq) {}

    private static @Nullable ReceiverInfo resolveInstanceReceiver(TreePath qualPath, Trees trees, SymbolKeys symbols) {
        if (trees.getElement(qualPath) instanceof TypeElement) {
            return null;
        }
        var key = receiverKey(qualPath, trees, symbols);
        if (key == null) {
            return null;
        }
        var tm = trees.getTypeMirror(qualPath);
        if (tm == null || tm.getKind().isPrimitive()) {
            return null;
        }
        var typeFq = symbols.erasedTypeName(tm);
        if (typeFq.isEmpty() || typeFq.equals("java.lang.Object") || typeFq.startsWith("[")) {
            return null;
        }
        return new ReceiverInfo(key, typeFq);
    }

    private static @Nullable String receiverKey(TreePath exprPath, Trees trees, SymbolKeys symbols) {
        var leaf = exprPath.getLeaf();
        if (leaf instanceof IdentifierTree id) {
            var name = id.getName().toString();
            if (name.equals("this") || name.equals("super")) {
                return name;
            }
            if (trees.getElement(exprPath) instanceof VariableElement ve) {
                if (ve.getKind() == ElementKind.FIELD) {
                    return "field:" + symbols.memberKey(ve);
                }
                return "var:" + ve.getSimpleName();
            }
            return null;
        }
        if (leaf instanceof MemberSelectTree ms) {
            if (ms.getIdentifier().contentEquals("this")) {
                return "this:" + ms.getExpression();
            }
            if (trees.getElement(exprPath) instanceof VariableElement ve && ve.getKind() == ElementKind.FIELD) {
                var basePath = AstTrees.unwrapParensPath(new TreePath(exprPath, ms.getExpression()));
                if (basePath.getLeaf() instanceof IdentifierTree id
                        && id.getName().contentEquals("this")) {
                    return "field:" + symbols.memberKey(ve);
                }
                var baseKey = receiverKey(basePath, trees, symbols);
                return baseKey != null ? baseKey + "." + ve.getSimpleName() : null;
            }
        }
        return null;
    }

    private static @Nullable String enclosingTypeFq(TreePath path, Trees trees) {
        for (var cur = path; cur != null; cur = cur.getParentPath()) {
            if (cur.getLeaf() instanceof ClassTree && trees.getElement(cur) instanceof TypeElement te) {
                return te.getQualifiedName().toString();
            }
        }
        return null;
    }
}
