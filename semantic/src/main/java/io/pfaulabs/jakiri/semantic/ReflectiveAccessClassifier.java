package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Pure AST helpers for reflective class, annotation, field, and method lookup detection
 * in {@link AstExtractor}.
 */
@UtilityClass
final class ReflectiveAccessClassifier {
    private static final Set<String> REFLECTIVE_ANNOTATION_QUERY_METHODS = Set.of(
            "isAnnotationPresent",
            "getAnnotation",
            "getDeclaredAnnotation",
            "getAnnotationsByType",
            "getDeclaredAnnotationsByType");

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

    /** A getter handle reads the field, a setter handle writes it, and any other handle may do both. */
    static List<RefFact> detectReflectiveFieldAccess(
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
        var kinds = List.of(RefKind.READ, RefKind.WRITE);
        if (ownerFq.equals("java.lang.invoke.MethodHandles.Lookup") && args.size() == 3) {
            if (methodName.equals("findSetter") || methodName.equals("findStaticSetter")) {
                kinds = List.of(RefKind.WRITE);
            } else if (methodName.equals("findGetter") || methodName.equals("findStaticGetter")) {
                kinds = List.of(RefKind.READ);
            } else if (!methodName.equals("findVarHandle") && !methodName.equals("findStaticVarHandle")) {
                return List.of();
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
            return List.of();
        }
        var fieldName = extractStringLiteral(fieldNameExpr);
        if (fieldName == null || fieldName.isEmpty()) {
            return List.of();
        }
        var targetType = resolveClassLiteralTypeElement(AstTrees.unwrapParensPath(classExprPath), trees);
        if (targetType == null) {
            return List.of();
        }
        var ve = findDeclaredOrInheritedField(targetType, fieldName);
        if (ve == null) {
            return List.of();
        }
        var key = symbols.memberKey(ve);
        var fieldOwner = SymbolKeys.enclosingTypeFq(ve);
        return kinds.stream()
                .map(kind -> new RefFact(fromDeclKey, key, fieldOwner, kind, pos, null, false))
                .toList();
    }

    static List<RefFact> detectReflectiveMethodAccess(
            MethodInvocationTree node,
            TreePath callPath,
            String ownerFq,
            String methodName,
            @Nullable String fromDeclKey,
            Pos pos,
            Trees trees,
            SymbolKeys symbols) {
        if (!ownerFq.equals("java.lang.invoke.MethodHandles.Lookup")) {
            return List.of();
        }
        var args = node.getArguments();
        boolean wantStatic;
        if (methodName.equals("findStatic") && args.size() == 3) {
            wantStatic = true;
        } else if ((methodName.equals("findVirtual") && args.size() == 3)
                || (methodName.equals("findSpecial") && args.size() == 4)) {
            wantStatic = false;
        } else {
            return List.of();
        }
        var targetMethodName = extractStringLiteral(args.get(1));
        if (targetMethodName == null || targetMethodName.isEmpty()) {
            return List.of();
        }
        var classArgPath = AstTrees.unwrapParensAndCastsPath(new TreePath(callPath, args.get(0)));
        var targetType = resolveReflectiveTargetType(classArgPath, node, callPath, trees);
        if (targetType == null) {
            return List.of();
        }
        var exactParams = extractMethodTypeParamTypes(
                AstTrees.unwrapParensAndCastsPath(new TreePath(callPath, args.get(2))), trees, symbols);
        var matches = findReflectiveMethods(targetType, targetMethodName, wantStatic, exactParams, symbols);
        if (matches.isEmpty()) {
            return List.of();
        }
        var refs = new ArrayList<RefFact>(matches.size());
        for (var m : matches) {
            refs.add(new RefFact(
                    fromDeclKey,
                    symbols.executableKey(m),
                    SymbolKeys.enclosingTypeFq(m),
                    RefKind.CALL,
                    pos,
                    null,
                    false));
        }
        return List.copyOf(refs);
    }

    private static @Nullable String resolveRuntimeAnnotationArgFq(TreePath callPath, ExpressionTree arg, Trees trees) {
        var annTe = extractClassTypeArg(new TreePath(callPath, arg), trees);
        if (annTe == null || annTe.getKind() != ElementKind.ANNOTATION_TYPE) {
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

    private static @Nullable TypeElement resolveReflectiveTargetType(
            TreePath classArgPath, MethodInvocationTree callNode, TreePath callPath, Trees trees) {
        var resolved = resolveClassTargetFromExpr(classArgPath, trees, 0);
        if (resolved != null) {
            return resolved;
        }
        if (isSameClassLookupReceiver(callNode, callPath, trees)) {
            return AstTrees.enclosingTypeElement(callPath, trees);
        }
        return null;
    }

    private static @Nullable TypeElement resolveClassTargetFromExpr(TreePath exprPath, Trees trees, int depth) {
        if (depth > 2) {
            return null;
        }
        var unwrapped = AstTrees.unwrapParensAndCastsPath(exprPath);
        var literalType = resolveClassLiteralTypeElement(unwrapped, trees);
        if (literalType != null) {
            return literalType;
        }
        var leaf = unwrapped.getLeaf();
        if (leaf instanceof MethodInvocationTree mi && mi.getArguments().size() == 1) {
            var nested = resolveClassTargetFromExpr(
                    new TreePath(unwrapped, mi.getArguments().get(0)), trees, depth + 1);
            if (nested != null) {
                return nested;
            }
        } else {
            var initPath = variableInitializerPath(unwrapped, trees);
            if (initPath != null) {
                var initTarget = resolveClassTargetFromExpr(initPath, trees, depth + 1);
                if (initTarget != null) {
                    return initTarget;
                }
            }
        }
        return extractClassTypeArg(unwrapped, trees);
    }

    private static boolean isSameClassLookupReceiver(MethodInvocationTree callNode, TreePath callPath, Trees trees) {
        if (!(callNode.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var recvPath = AstTrees.unwrapParensAndCastsPath(new TreePath(new TreePath(callPath, ms), ms.getExpression()));
        if (isMethodHandlesLookupCall(recvPath, trees)) {
            return true;
        }
        var initPath = variableInitializerPath(recvPath, trees);
        return initPath != null && isMethodHandlesLookupCall(AstTrees.unwrapParensAndCastsPath(initPath), trees);
    }

    private static @Nullable TreePath variableInitializerPath(TreePath exprPath, Trees trees) {
        if (!(exprPath.getLeaf() instanceof IdentifierTree)
                || !(trees.getElement(exprPath) instanceof VariableElement ve)) {
            return null;
        }
        var varPath = trees.getPath(ve);
        if (varPath != null && varPath.getLeaf() instanceof VariableTree vt && vt.getInitializer() != null) {
            return new TreePath(varPath, vt.getInitializer());
        }
        return null;
    }

    private static @Nullable TypeElement extractClassTypeArg(TreePath exprPath, Trees trees) {
        if (trees.getTypeMirror(exprPath) instanceof DeclaredType dt
                && dt.asElement() instanceof TypeElement clsTe
                && clsTe.getQualifiedName().contentEquals("java.lang.Class")
                && dt.getTypeArguments().size() == 1
                && dt.getTypeArguments().get(0) instanceof DeclaredType argDt
                && argDt.asElement() instanceof TypeElement targetTe) {
            return targetTe;
        }
        return null;
    }

    private static boolean isMethodHandlesLookupCall(TreePath exprPath, Trees trees) {
        return exprPath.getLeaf() instanceof MethodInvocationTree
                && trees.getElement(exprPath) instanceof ExecutableElement ee
                && SymbolKeys.enclosingTypeFq(ee).equals("java.lang.invoke.MethodHandles")
                && ee.getSimpleName().contentEquals("lookup");
    }

    private static @Nullable List<String> extractMethodTypeParamTypes(
            TreePath mtPath, Trees trees, SymbolKeys symbols) {
        if (!(mtPath.getLeaf() instanceof MethodInvocationTree mi)
                || !(trees.getElement(mtPath) instanceof ExecutableElement ee)
                || !SymbolKeys.enclosingTypeFq(ee).equals("java.lang.invoke.MethodType")
                || !ee.getSimpleName().contentEquals("methodType")) {
            return null;
        }
        var mtArgs = mi.getArguments();
        if (mtArgs.isEmpty()) {
            return null;
        }
        if (mtArgs.size() == 1) {
            return List.of();
        }
        var eeParams = ee.getParameters();
        if (mtArgs.size() == 2) {
            var arg1Path = AstTrees.unwrapParensAndCastsPath(new TreePath(mtPath, mtArgs.get(1)));
            if (arg1Path.getLeaf() instanceof NewArrayTree nat) {
                var inits = nat.getInitializers();
                return inits == null ? null : resolveClassLiteralList(arg1Path, inits, trees, symbols);
            }
            if (eeParams.size() == 2
                    && !symbols.erasedTypeName(eeParams.get(1).asType()).equals("java.lang.Class")) {
                return null;
            }
        }
        return resolveClassLiteralList(mtPath, mtArgs.subList(1, mtArgs.size()), trees, symbols);
    }

    private static @Nullable List<String> resolveClassLiteralList(
            TreePath parentPath, List<? extends ExpressionTree> exprs, Trees trees, SymbolKeys symbols) {
        var out = new ArrayList<String>(exprs.size());
        for (var expr : exprs) {
            var typeName = resolveClassLiteralErasedName(
                    AstTrees.unwrapParensAndCastsPath(new TreePath(parentPath, expr)), trees, symbols);
            if (typeName == null) {
                return null;
            }
            out.add(typeName);
        }
        return List.copyOf(out);
    }

    private static @Nullable String resolveClassLiteralErasedName(TreePath exprPath, Trees trees, SymbolKeys symbols) {
        if (!(exprPath.getLeaf() instanceof MemberSelectTree ms)) {
            return null;
        }
        if (ms.getIdentifier().contentEquals("class")) {
            return AstTrees.classLiteralType(ms, exprPath, trees, symbols);
        }
        if (ms.getIdentifier().contentEquals("TYPE") && trees.getElement(exprPath) instanceof VariableElement ve) {
            return switch (SymbolKeys.enclosingTypeFq(ve)) {
                case "java.lang.Boolean" -> "boolean";
                case "java.lang.Byte" -> "byte";
                case "java.lang.Short" -> "short";
                case "java.lang.Integer" -> "int";
                case "java.lang.Long" -> "long";
                case "java.lang.Character" -> "char";
                case "java.lang.Float" -> "float";
                case "java.lang.Double" -> "double";
                case "java.lang.Void" -> "void";
                default -> null;
            };
        }
        return null;
    }

    private static List<ExecutableElement> findReflectiveMethods(
            TypeElement start,
            String methodName,
            boolean wantStatic,
            @Nullable List<String> exactParams,
            SymbolKeys symbols) {
        var seenSignatures = new TreeSet<String>();
        var matches = new TreeMap<String, ExecutableElement>();
        forEachTypeInHierarchy(
                start,
                !wantStatic,
                owner -> collectMatchingMethods(
                        owner, methodName, wantStatic, exactParams, seenSignatures, matches, symbols));
        return List.copyOf(matches.values());
    }

    private static boolean collectMatchingMethods(
            TypeElement owner,
            String methodName,
            boolean wantStatic,
            @Nullable List<String> exactParams,
            Set<String> seenSignatures,
            Map<String, ExecutableElement> matches,
            SymbolKeys symbols) {
        for (var member : owner.getEnclosedElements()) {
            if (!(member instanceof ExecutableElement ee)
                    || ee.getKind() != ElementKind.METHOD
                    || !ee.getSimpleName().contentEquals(methodName)
                    || ee.getModifiers().contains(Modifier.STATIC) != wantStatic) {
                continue;
            }
            if (exactParams != null) {
                if (matchesErasedParams(ee, exactParams, symbols)) {
                    matches.put(symbols.executableKey(ee), ee);
                    return true;
                }
            } else {
                var key = symbols.executableKey(ee);
                var paren = key.indexOf('(');
                var sig = paren >= 0 ? key.substring(paren) : key;
                if (seenSignatures.add(sig)) {
                    matches.put(key, ee);
                }
            }
        }
        return false;
    }

    private static boolean matchesErasedParams(ExecutableElement ee, List<String> exactParams, SymbolKeys symbols) {
        var params = ee.getParameters();
        if (params.size() != exactParams.size()) {
            return false;
        }
        for (var i = 0; i < params.size(); i++) {
            if (!symbols.erasedTypeName(params.get(i).asType()).equals(exactParams.get(i))) {
                return false;
            }
        }
        return true;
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
        var found = new ArrayList<VariableElement>(1);
        forEachTypeInHierarchy(start, true, owner -> {
            var direct = findDirectField(owner, fieldName);
            if (direct != null) {
                found.add(direct);
                return true;
            }
            return false;
        });
        return found.isEmpty() ? null : found.getFirst();
    }

    /** Walks superclasses then superinterfaces in deterministic order, stopping early when {@code stopOn} returns true. */
    private static void forEachTypeInHierarchy(
            TypeElement start, boolean walkInterfaces, Predicate<TypeElement> stopOn) {
        var visited = new TreeSet<String>();
        var interfaces = new ArrayDeque<TypeElement>();
        var cur = start;
        while (cur != null) {
            var fq = cur.getQualifiedName().toString();
            if (fq.isEmpty() || !visited.add(fq)) {
                break;
            }
            if (stopOn.test(cur)) {
                return;
            }
            if (walkInterfaces) {
                SymbolKeys.enqueueDirectInterfaces(cur, interfaces);
            }
            cur = SymbolKeys.superclassElement(cur);
        }
        while (!interfaces.isEmpty()) {
            var iface = interfaces.poll();
            var fq = iface.getQualifiedName().toString();
            if (fq.isEmpty() || !visited.add(fq)) {
                continue;
            }
            if (stopOn.test(iface)) {
                return;
            }
            SymbolKeys.enqueueDirectInterfaces(iface, interfaces);
        }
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
}
