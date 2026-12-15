package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.github.onemorelint.jakiri.semantic.Facts.AnnotationFact;
import io.github.onemorelint.jakiri.semantic.Facts.ArgNullability;
import io.github.onemorelint.jakiri.semantic.Facts.BodyFact;
import io.github.onemorelint.jakiri.semantic.Facts.CloneFact;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import io.github.onemorelint.jakiri.semantic.Facts.ReturnNullability;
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
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            boolean isCtor,
            boolean isOverride,
            boolean isRecordAccessor,
            boolean isTestUnit,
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
                    hasBody, false, null, null, false, null, null, false, null,
                    ReturnNullability.UNKNOWN, hasClockParam, isTestMethod, isMainMethod, null
            );
        }

        // 1. Pass-through check
        var isPassThrough = false;
        String ptTargetKey = null;
        String ptTargetName = null;
        var ptSameFile = false;
        String ptReceiverFieldKey = null;
        String ptReceiverTypeFq = null;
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
                var callPath = TreePath.getPath(methodPath, call);
                if (callPath != null && trees.getElement(callPath) instanceof ExecutableElement targetEe) {
                    var tk = symbols.symbolKey(targetEe);
                    if (tk != null && !tk.equals(symbols.symbolKey(ee))
                            && isSimplePassThroughReceiver(call.getMethodSelect(), callPath)
                            && sameErasedParamTypes(ee, targetEe)) {
                        var ownRet = symbols.erasedTypeName(ee.getReturnType());
                        var targetRet = symbols.erasedTypeName(targetEe.getReturnType());
                        if (ownRet.equals(targetRet) || ownRet.equals("void")) {
                            isPassThrough = true;
                            ptTargetKey = tk;
                            ptTargetName = targetEe.getEnclosingElement() instanceof TypeElement te
                                    ? te.getSimpleName() + "." + targetEe.getSimpleName()
                                    : targetEe.getSimpleName().toString();
                            ptSameFile = targetEe.getEnclosingElement().equals(owner);
                            var recvField = resolveReceiverField(call.getMethodSelect(), callPath);
                            if (recvField != null) {
                                ptReceiverFieldKey = symbols.symbolKey(recvField);
                                ptReceiverTypeFq = symbols.erasedTypeName(recvField.asType());
                            }
                        }
                    }
                }
            }
        }

        // 2. Fake implementation check
        var isFake = false;
        String fakeReason = null;
        if (!isTestMethod && !isMainMethod && !owner.getModifiers().contains(Modifier.ABSTRACT)) {
            var bodySlice = locator.slice(declPos);
            var hasTodo = containsTodoMarker(bodySlice);
            var stmts = body.getStatements();
            if (stmts.isEmpty()) {
                if (hasTodo) {
                    isFake = true;
                    fakeReason = "empty method body with TODO/FIXME comment";
                }
            } else if (stmts.size() == 1) {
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
                        var explicitStub = hasTodo
                                || mentionsNotImplemented(nc.getArguments());
                        if (!intentionalUnsupported && (explicitStub || !isOverride)) {
                            isFake = true;
                            fakeReason = "throws " + thrown + " placeholder";
                        }
                    }
                } else if (st instanceof ReturnTree rt && hasTodo && isTrivialStubReturn(rt.getExpression())) {
                    isFake = true;
                    fakeReason = "returns placeholder `" + rt.getExpression() + "` with TODO/FIXME comment";
                }
            }
        }

        // 3. Return nullability & semantic clone fingerprint
        var retNull = analyzeReturnNullability(ee, body, methodPath);
        CloneFact cloneFact = (!isTestUnit && !isTestMethod) ? cloneFingerprinter.fingerprint(node, methodPath, ee) : null;
        return new BodyFact(
                true, isPassThrough, ptTargetKey, ptTargetName, ptSameFile,
                ptReceiverFieldKey, ptReceiverTypeFq,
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
        if (expr.getKind() == Tree.Kind.NULL_LITERAL) return ArgNullability.NULLABLE;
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
            if (isOptionalEmptyOrNullableCall(mi)) return ArgNullability.OPTIONAL_OTHER;
            if (exprPath != null && trees.getElement(exprPath) instanceof ExecutableElement ee) {
                if (ee.getReturnType().getKind().isPrimitive()) return ArgNullability.NON_NULL;
                if (SymbolKeys.hasNullableAnnotation(ee)) return ArgNullability.NULLABLE;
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
            if (el instanceof VariableElement ve) {
                if (ve.getKind() == ElementKind.ENUM_CONSTANT) return ArgNullability.NON_NULL;
                if (SymbolKeys.hasNullableAnnotation(ve)) return ArgNullability.NULLABLE;
            }
        }
        return ArgNullability.UNKNOWN;
    }

    private ReturnNullability analyzeReturnNullability(ExecutableElement ee, BlockTree body, TreePath methodPath) {
        var ret = ee.getReturnType();
        if (ret.getKind() == TypeKind.VOID || ret.getKind().isPrimitive()) {
            return ReturnNullability.UNKNOWN;
        }
        var isOptional = symbols.erasedTypeName(ret).equals("java.util.Optional");
        var returns = new ArrayList<ExpressionTree>();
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
                if (node.getExpression() != null) returns.add(node.getExpression());
                return null;
            }
        }.scan(new TreePath(methodPath, body), null);

        if (returns.isEmpty()) return ReturnNullability.UNKNOWN;
        if (isOptional) {
            for (var expr : returns) {
                if (!isOptionalOfCall(expr)) return ReturnNullability.MAYBE_EMPTY_OPTIONAL;
            }
            return ReturnNullability.ALWAYS_OPTIONAL_OF;
        }
        for (var expr : returns) {
            if (classifyArgNullability(expr, TreePath.getPath(methodPath, expr)) != ArgNullability.NON_NULL) {
                return ReturnNullability.MAYBE_NULL;
            }
        }
        return ReturnNullability.ALWAYS_NON_NULL;
    }

    private boolean isJavaMainMethod(ExecutableElement ee) {
        if (!ee.getSimpleName().contentEquals("main") || ee.getReturnType().getKind() != TypeKind.VOID) {
            return false;
        }
        if (ee.getParameters().isEmpty()) {
            return !ee.getModifiers().contains(Modifier.PRIVATE);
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
        var recvPath = TreePath.getPath(callPath, recv);
        if (recvPath != null && trees.getElement(recvPath) instanceof VariableElement ve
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
                var recvPath = TreePath.getPath(callPath, recv);
                if (recvPath != null) {
                    var el = trees.getElement(recvPath);
                    return el instanceof TypeElement
                            || (el instanceof VariableElement ve && ve.getKind() == ElementKind.FIELD);
                }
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
        return expr instanceof MethodInvocationTree mi
                && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("of")
                && ms.getExpression().toString().endsWith("Optional");
    }

    private static boolean isOptionalEmptyOrNullableCall(ExpressionTree expr) {
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var n = ms.getIdentifier().toString();
            return (n.equals("empty") || n.equals("ofNullable")) && ms.getExpression().toString().endsWith("Optional");
        }
        return false;
    }

    static boolean isTrivialStubReturn(ExpressionTree expr) {
        if (expr == null) return false;
        if (expr instanceof LiteralTree) return true;
        var s = expr.toString().replace(" ", "");
        return s.equals("List.of()") || s.equals("Set.of()") || s.equals("Map.of()")
                || s.equals("Optional.empty()") || s.equals("Collections.emptyList()")
                || s.equals("Collections.emptyMap()") || s.equals("Collections.emptySet()");
    }

    static boolean containsTodoMarker(String text) {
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
                if (containsTodoMarker(s) || lower.contains("unimplemented") || lower.contains("stub")) {
                    return true;
                }
            }
        }
        return false;
    }
}
