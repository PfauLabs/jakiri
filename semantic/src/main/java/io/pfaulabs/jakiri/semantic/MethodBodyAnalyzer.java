package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.ArgNullability;
import io.pfaulabs.jakiri.semantic.Facts.BodyFact;
import io.pfaulabs.jakiri.semantic.Facts.CloneFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ReturnNullability;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;

/**
 * Analyzes method bodies and call arguments for {@code pass-through}, {@code pass-through-layer},
 * {@code fake-implementation}, {@code semantic-clone}, and {@code overwide-contract} ({@code @Nullable} and {@code Optional<T>}).
 */
final class MethodBodyAnalyzer {
    private static final Set<String> TEST_METHOD_ANNOTATIONS = Set.of(
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.params.ParameterizedTest",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.Test",
            "org.testng.annotations.Test"
    );

    private static final Set<String> BEHAVIORAL_WRAPPER_ANNOTATIONS = Set.of(
            "org.springframework.transaction.annotation.Transactional",
            "jakarta.transaction.Transactional",
            "javax.transaction.Transactional",
            "org.springframework.cache.annotation.Cacheable",
            "org.springframework.cache.annotation.CacheEvict",
            "org.springframework.cache.annotation.CachePut",
            "org.springframework.scheduling.annotation.Async",
            "org.springframework.scheduling.annotation.Scheduled",
            "org.springframework.security.access.prepost.PreAuthorize",
            "org.springframework.retry.annotation.Retryable",
            "io.github.resilience4j.retry.annotation.Retry",
            "io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker",
            "org.springframework.context.annotation.Bean",
            "io.micronaut.context.annotation.Bean",
            "jakarta.enterprise.inject.Produces",
            "javax.enterprise.inject.Produces",
            "dagger.Provides",
            "com.google.inject.Provides",
            "jakarta.annotation.PostConstruct",
            "javax.annotation.PostConstruct",
            "jakarta.annotation.PreDestroy",
            "javax.annotation.PreDestroy",
            "lombok.Synchronized"
    );

    private final Trees trees;
    private final SymbolKeys symbols;
    private final CloneFingerprinter cloneFingerprinter;

    MethodBodyAnalyzer(Trees trees, SymbolKeys symbols) {
        this.trees = trees;
        this.symbols = symbols;
        this.cloneFingerprinter = new CloneFingerprinter(trees, symbols);
    }

    BodyFact analyzeBody(
            MethodTree node,
            TreePath methodPath,
            String selfKey,
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            boolean isCtor,
            boolean isOverride,
            boolean isRecordAccessor,
            boolean isTestUnit,
            TypeFact retType,
            Pos declPos,
            SourceLocator locator
    ) {
        var body = node.getBody();
        var hasBody = body != null;
        var isTestMethod = SymbolKeys.hasAnyAnnotation(annos, TEST_METHOD_ANNOTATIONS)
                || (isTestUnit && ee.getSimpleName().toString().startsWith("test") && ee.getParameters().isEmpty());
        var isMainMethod = isJavaMainMethod(ee);
        var hasClockParam = ee.getParameters().stream()
                .anyMatch(p -> symbols.erasedTypeName(p.asType()).equals("java.time.Clock"));

        if (!hasBody || isCtor || isRecordAccessor) {
            return new BodyFact(
                    hasBody, false, null, null, null, false, null,
                    ReturnNullability.UNKNOWN, hasClockParam, isTestMethod, isMainMethod, null
            );
        }

        // 1. Pass-through check
        var isPassThrough = false;
        String ptTargetKey = null;
        String ptTargetName = null;
        String ptReceiverFieldKey = null;
        if (!isOverride
                && !ee.getModifiers().contains(Modifier.SYNCHRONIZED)
                && !SymbolKeys.hasAnyAnnotation(annos, BEHAVIORAL_WRAPPER_ANNOTATIONS)
                && !isMainMethod
                && !isTestMethod
                && body.getStatements().size() == 1) {
            var only = body.getStatements().get(0);
            MethodInvocationTree call = null;
            if (only instanceof ReturnTree rt && rt.getExpression() instanceof MethodInvocationTree mi) {
                call = mi;
            } else if (only instanceof ExpressionStatementTree est && est.getExpression() instanceof MethodInvocationTree mi) {
                call = mi;
            }
            if (call != null && forwardsParamsVerbatim(node.getParameters(), call.getArguments())) {
                var callPath = new TreePath(new TreePath(new TreePath(methodPath, body), only), call);
                if (trees.getElement(callPath) instanceof ExecutableElement targetEe) {
                    var tk = symbols.symbolKey(targetEe);
                    if (tk != null && !tk.equals(selfKey)
                            && isSimplePassThroughReceiver(call.getMethodSelect(), callPath)
                            && sameErasedParamTypes(ee, targetEe)) {
                        var ownRet = retType != null ? retType.fqName() : symbols.erasedTypeName(ee.getReturnType());
                        var targetRet = symbols.erasedTypeName(targetEe.getReturnType());
                        if (ownRet.equals(targetRet) || ownRet.equals("void")) {
                            isPassThrough = true;
                            ptTargetKey = tk;
                            ptTargetName = targetEe.getEnclosingElement() instanceof TypeElement te
                                    ? te.getSimpleName() + "." + targetEe.getSimpleName()
                                    : targetEe.getSimpleName().toString();
                            var recvField = resolveReceiverField(call.getMethodSelect(), callPath);
                            if (recvField != null) {
                                ptReceiverFieldKey = symbols.symbolKey(recvField);
                            }
                        }
                    }
                }
            }
        }

        // 2. Fake implementation check
        var isFake = false;
        String fakeReason = null;
        var stmts = body.getStatements();
        if (!isTestMethod && !isMainMethod && !owner.getModifiers().contains(Modifier.ABSTRACT) && stmts.size() <= 1) {
            if (stmts.isEmpty()) {
                if (containsTodoMarker(locator.slice(locator.treePos(body)))) {
                    isFake = true;
                    fakeReason = "empty method body with TODO/FIXME comment";
                }
            } else {
                var st = stmts.get(0);
                if (st instanceof ThrowTree tt && tt.getExpression() instanceof NewClassTree nc) {
                    var thrown = nc.getIdentifier().toString();
                    var isUoe = thrown.endsWith("UnsupportedOperationException");
                    var isNie = thrown.endsWith("NotImplementedError") || thrown.endsWith("NotImplementedException");
                    if (isNie) {
                        isFake = true;
                        fakeReason = "throws " + thrown + " placeholder";
                    } else if (isUoe) {
                        var ownerSimple = owner.getSimpleName().toString().toLowerCase(Locale.ROOT);
                        var isImmutableOwner = ownerSimple.contains("immutable")
                                || ownerSimple.contains("unmodifiable")
                                || ownerSimple.contains("readonly")
                                || ownerSimple.contains("noop")
                                || ownerSimple.startsWith("empty");
                        var intentionalUnsupported = isImmutableOwner
                                || mentionsIntentionalUnsupported(nc.getArguments());
                        if (!intentionalUnsupported
                                && (!isOverride
                                || mentionsNotImplemented(nc.getArguments())
                                || containsTodoMarker(locator.slice(locator.treePos(body))))) {
                            isFake = true;
                            fakeReason = "throws " + thrown + " placeholder";
                        }
                    }
                } else if (st instanceof ReturnTree rt
                        && isTrivialStubReturn(rt.getExpression())
                        && containsTodoMarker(locator.slice(locator.treePos(body)))) {
                    isFake = true;
                    fakeReason = "returns placeholder `" + rt.getExpression() + "` with TODO/FIXME comment";
                }
            }
        }

        // 3. Return nullability & semantic clone fingerprint
        var retNull = analyzeReturnNullability(retType, body, methodPath);
        CloneFact cloneFact = (!isTestUnit && !isTestMethod) ? cloneFingerprinter.fingerprint(node, methodPath, ee) : null;
        return new BodyFact(
                true, isPassThrough, ptTargetKey, ptTargetName,
                ptReceiverFieldKey,
                isFake, fakeReason, retNull, hasClockParam, isTestMethod, isMainMethod, cloneFact
        );
    }

    ArgNullability classifyArgNullability(ExpressionTree expr, TreePath exprPath) {
        if (expr == null) return ArgNullability.UNKNOWN;
        if (expr instanceof ParenthesizedTree pt) {
            return classifyArgNullability(
                    pt.getExpression(),
                    exprPath == null ? null : new TreePath(exprPath, pt.getExpression())
            );
        }
        if (expr.getKind() == Tree.Kind.NULL_LITERAL) return ArgNullability.UNKNOWN;
        if (expr instanceof LiteralTree
                || expr instanceof NewClassTree
                || expr instanceof NewArrayTree
                || expr instanceof LambdaExpressionTree
                || expr instanceof MemberReferenceTree
                || expr instanceof BinaryTree
                || expr instanceof UnaryTree) {
            return ArgNullability.NON_NULL;
        }
        if (expr instanceof MethodInvocationTree mi) {
            if (isOptionalOfCall(mi)) return ArgNullability.OPTIONAL_OF;
            if (exprPath != null && trees.getElement(exprPath) instanceof ExecutableElement ee) {
                if (ee.getReturnType().getKind().isPrimitive()) return ArgNullability.NON_NULL;
                var owner = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                var name = ee.getSimpleName().toString();
                if ((owner.equals("java.util.List") || owner.equals("java.util.Set") || owner.equals("java.util.Map"))
                        && name.equals("of")) {
                    return ArgNullability.NON_NULL;
                }
                if (owner.equals("java.lang.String") && (name.equals("valueOf") || name.equals("format"))) {
                    return ArgNullability.NON_NULL;
                }
                if (owner.equals("java.util.Objects") && name.equals("requireNonNull")) {
                    return ArgNullability.NON_NULL;
                }
            }
        }
        if (expr instanceof IdentifierTree id && id.getName().contentEquals("this")) {
            return ArgNullability.NON_NULL;
        }
        if (exprPath != null) {
            var tm = trees.getTypeMirror(exprPath);
            if (tm != null && tm.getKind().isPrimitive()) return ArgNullability.NON_NULL;
            var el = trees.getElement(exprPath);
            if (el instanceof VariableElement ve && ve.getKind() == ElementKind.ENUM_CONSTANT) {
                return ArgNullability.NON_NULL;
            }
        }
        return ArgNullability.UNKNOWN;
    }

    private ReturnNullability analyzeReturnNullability(TypeFact retType, BlockTree body, TreePath methodPath) {
        if (retType == null || retType.isPrimitive() || (!retType.isNullableAnnotated() && !retType.isOptional())) {
            return ReturnNullability.UNKNOWN;
        }
        var returns = new ArrayList<TreePath>();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree node, Void p) {
                return null;
            }

            @Override
            public Void visitReturn(ReturnTree node, Void p) {
                if (node.getExpression() != null) {
                    returns.add(new TreePath(getCurrentPath(), node.getExpression()));
                }
                return null;
            }
        }.scan(new TreePath(methodPath, body), null);

        if (returns.isEmpty()) return ReturnNullability.UNKNOWN;
        if (retType.isOptional()) {
            for (var exprPath : returns) {
                if (!isOptionalOfCall((ExpressionTree) exprPath.getLeaf())) return ReturnNullability.MAYBE_EMPTY_OPTIONAL;
            }
            return ReturnNullability.ALWAYS_OPTIONAL_OF;
        }
        for (var exprPath : returns) {
            if (classifyArgNullability((ExpressionTree) exprPath.getLeaf(), exprPath) != ArgNullability.NON_NULL) {
                return ReturnNullability.MAYBE_NULL;
            }
        }
        return ReturnNullability.ALWAYS_NON_NULL;
    }

    private boolean isJavaMainMethod(ExecutableElement ee) {
        if (!ee.getSimpleName().contentEquals("main")
                || ee.getReturnType().getKind() != TypeKind.VOID
                || ee.getModifiers().contains(Modifier.PRIVATE)) {
            return false;
        }
        if (ee.getParameters().isEmpty()) {
            return true;
        }
        return ee.getParameters().size() == 1
                && symbols.erasedTypeName(ee.getParameters().get(0).asType()).equals("java.lang.String[]");
    }

    private boolean sameErasedParamTypes(ExecutableElement wrapper, ExecutableElement target) {
        var wp = wrapper.getParameters();
        var tp = target.getParameters();
        if (wp.size() != tp.size()) return false;
        for (var i = 0; i < wp.size(); i++) {
            if (!symbols.erasedTypeName(wp.get(i).asType()).equals(symbols.erasedTypeName(tp.get(i).asType()))) {
                return false;
            }
        }
        return true;
    }

    private VariableElement resolveReceiverField(ExpressionTree select, TreePath callPath) {
        if (!(select instanceof MemberSelectTree ms)) return null;
        var recv = ms.getExpression();
        var recvPath = new TreePath(new TreePath(callPath, ms), recv);
        if (trees.getElement(recvPath) instanceof VariableElement ve
                && ve.getKind() == ElementKind.FIELD) {
            return ve;
        }
        return null;
    }

    private boolean isSimplePassThroughReceiver(ExpressionTree select, TreePath callPath) {
        if (select instanceof IdentifierTree) return true;
        if (select instanceof MemberSelectTree ms) {
            var recv = ms.getExpression();
            if (recv instanceof IdentifierTree id) {
                if (id.getName().contentEquals("this") || id.getName().contentEquals("super")) return true;
                var recvPath = new TreePath(new TreePath(callPath, ms), recv);
                var el = trees.getElement(recvPath);
                return el instanceof TypeElement
                        || (el instanceof VariableElement ve && ve.getKind() == ElementKind.FIELD);
            }
            if (recv instanceof MemberSelectTree inner && inner.getExpression() instanceof IdentifierTree id
                    && id.getName().contentEquals("this")) {
                return true;
            }
        }
        return false;
    }

    private static boolean forwardsParamsVerbatim(
            List<? extends VariableTree> params,
            List<? extends ExpressionTree> args
    ) {
        if (params.size() != args.size()) return false;
        for (var i = 0; i < params.size(); i++) {
            if (!(args.get(i) instanceof IdentifierTree id) || !id.getName().equals(params.get(i).getName())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOptionalOfCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)
                || !ms.getIdentifier().contentEquals("of")) {
            return false;
        }
        var recv = ms.getExpression();
        if (recv instanceof IdentifierTree id) {
            return id.getName().toString().endsWith("Optional");
        }
        if (recv instanceof MemberSelectTree recvMs) {
            return recvMs.getIdentifier().toString().endsWith("Optional");
        }
        return false;
    }

    static boolean isTrivialStubReturn(ExpressionTree expr) {
        if (expr == null) return false;
        if (expr instanceof LiteralTree) return true;
        if (expr instanceof MethodInvocationTree mi
                && mi.getArguments().isEmpty()
                && mi.getTypeArguments().isEmpty()
                && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getExpression() instanceof IdentifierTree id) {
            var owner = id.getName().toString();
            var m = ms.getIdentifier().toString();
            return (m.equals("of") && (owner.equals("List") || owner.equals("Set") || owner.equals("Map")))
                    || (m.equals("empty") && owner.equals("Optional"))
                    || (owner.equals("Collections")
                    && (m.equals("emptyList") || m.equals("emptyMap") || m.equals("emptySet")));
        }
        return false;
    }

    static boolean containsTodoMarker(String text) {
        var len = text.length();
        var i = 0;
        while (i < len) {
            var c = text.charAt(i);
            var next = i + 1 < len ? text.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                var start = i + 2;
                i = start;
                while (i < len && text.charAt(i) != '\n') {
                    i++;
                }
                if (hasTodoKeyword(text.substring(start, i))) {
                    return true;
                }
            } else if (c == '/' && next == '*') {
                var start = i + 2;
                var end = text.indexOf("*/", start);
                var commentEnd = end >= 0 ? end : len;
                if (hasTodoKeyword(text.substring(start, commentEnd))) {
                    return true;
                }
                i = end >= 0 ? end + 2 : len;
            } else if (c == '"' && i + 2 < len && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                var start = i + 3;
                i = start;
                while (i < len) {
                    if (text.charAt(i) == '\\' && i + 1 < len) {
                        i += 2;
                    } else if (i + 2 < len && text.charAt(i) == '"' && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                        break;
                    } else {
                        i++;
                    }
                }
                if (hasTodoKeyword(text.substring(start, Math.min(i, len)))) {
                    return true;
                }
                i = Math.min(len, i + 3);
            } else if (c == '"') {
                var start = i + 1;
                i = start;
                while (i < len) {
                    var ch = text.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        i += 2;
                    } else if (ch == '"') {
                        break;
                    } else {
                        i++;
                    }
                }
                if (hasTodoKeyword(text.substring(start, Math.min(i, len)))) {
                    return true;
                }
                i = Math.min(len, i + 1);
            } else if (c == '\'') {
                i++;
                while (i < len) {
                    var ch = text.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        i += 2;
                    } else {
                        i++;
                        if (ch == '\'') {
                            break;
                        }
                    }
                }
            } else {
                i++;
            }
        }
        return false;
    }

    private static boolean hasTodoKeyword(String text) {
        var upper = text.toUpperCase(Locale.ROOT);
        return upper.contains("TODO") || upper.contains("FIXME") || upper.contains("XXX")
                || upper.contains("NOT IMPLEMENTED") || upper.contains("NOT YET IMPLEMENTED")
                || upper.contains("PLACEHOLDER");
    }

    private static boolean mentionsIntentionalUnsupported(List<? extends ExpressionTree> args) {
        for (var arg : args) {
            if (arg instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                var lower = s.toLowerCase(Locale.ROOT);
                if (lower.contains("immutable") || lower.contains("unmodifiable")
                        || lower.contains("read-only") || lower.contains("readonly")
                        || lower.contains("don't support") || lower.contains("does not support")
                        || lower.contains("not supported")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean mentionsNotImplemented(List<? extends ExpressionTree> args) {
        for (var arg : args) {
            if (arg instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                var lower = s.toLowerCase(Locale.ROOT);
                if (hasTodoKeyword(s) || lower.contains("unimplemented") || lower.contains("stub")) {
                    return true;
                }
            }
        }
        return false;
    }
}
