package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.ArgNullability;
import io.pfaulabs.jakiri.semantic.Facts.BodyFact;
import io.pfaulabs.jakiri.semantic.Facts.CloneFact;
import io.pfaulabs.jakiri.semantic.Facts.ReturnNullability;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import org.jspecify.annotations.Nullable;

/**
 * Analyzes method bodies and call arguments for {@code pass-through}, {@code pass-through-layer},
 * {@code fake-implementation}, {@code semantic-clone}, and {@code overwide-contract} ({@code @Nullable} and {@code Optional<T>}).
 */
final class MethodBodyAnalyzer {
    static final Set<String> TEST_METHOD_ANNOTATIONS = Set.of(
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.params.ParameterizedTest",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.Test",
            "org.testng.annotations.Test");

    static final Set<String> TEST_METHOD_SIMPLE_NAMES =
            TEST_METHOD_ANNOTATIONS.stream().map(SymbolKeys::simpleName).collect(Collectors.toUnmodifiableSet());

    private static final Set<String> OPTIONAL_TYPES = Set.of(
            "java.util.Optional",
            "java.util.OptionalInt",
            "java.util.OptionalLong",
            "java.util.OptionalDouble",
            "com.google.common.base.Optional");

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
            "lombok.Synchronized");

    record MethodContext(
            String selfKey,
            ExecutableElement element,
            TypeElement owner,
            List<AnnotationFact> annotations,
            boolean isOverride,
            boolean isRecordAccessor,
            boolean isTestUnit,
            @Nullable TypeFact returnType) {
        boolean isConstructor() {
            return element.getKind() == ElementKind.CONSTRUCTOR;
        }
    }

    private record PassThroughInfo(
            String targetKey, String targetName, @Nullable String receiverFieldKey) {}

    private final Trees trees;
    private final SymbolKeys symbols;
    private final CloneFingerprinter cloneFingerprinter;

    MethodBodyAnalyzer(
            Trees trees, SymbolKeys symbols, Function<TypeElement, @Nullable String> externalOriginResolver) {
        this.trees = trees;
        this.symbols = symbols;
        this.cloneFingerprinter = new CloneFingerprinter(trees, symbols, externalOriginResolver);
    }

    BodyFact analyzeBody(MethodTree node, TreePath methodPath, MethodContext ctx, SourceLocator locator) {
        var body = node.getBody();
        var hasBody = body != null;
        var ee = ctx.element();
        var isTestMethod = SymbolKeys.hasAnyAnnotation(ctx.annotations(), TEST_METHOD_ANNOTATIONS)
                || (ctx.isTestUnit()
                        && ee.getSimpleName().toString().startsWith("test")
                        && ee.getParameters().isEmpty());
        var isMainMethod = isJavaMainMethod(ee);
        var hasClockParam = ee.getParameters().stream()
                .anyMatch(p -> symbols.erasedTypeName(p.asType()).equals("java.time.Clock"));

        if (body == null || ctx.isConstructor() || ctx.isRecordAccessor()) {
            return BodyFact.builder()
                    .hasBody(hasBody)
                    .hasClockParam(hasClockParam)
                    .isTestMethod(isTestMethod)
                    .isMainMethod(isMainMethod)
                    .build();
        }

        var passThrough = detectPassThrough(node, body, methodPath, ctx, isTestMethod, isMainMethod);
        var fakeReason = detectFakeImplReason(body, methodPath, ctx, isTestMethod, isMainMethod, locator);
        var retNull = analyzeReturnNullability(ctx.returnType(), body, methodPath);
        CloneFact cloneFact =
                (!ctx.isTestUnit() && !isTestMethod) ? cloneFingerprinter.fingerprint(node, methodPath, ee) : null;

        return BodyFact.builder()
                .hasBody(true)
                .isPassThrough(passThrough != null)
                .passThroughTargetKey(passThrough != null ? passThrough.targetKey() : null)
                .passThroughTargetName(passThrough != null ? passThrough.targetName() : null)
                .passThroughReceiverFieldKey(passThrough != null ? passThrough.receiverFieldKey() : null)
                .isFakeImpl(fakeReason != null)
                .fakeReason(fakeReason)
                .returnNullability(retNull)
                .hasClockParam(hasClockParam)
                .isTestMethod(isTestMethod)
                .isMainMethod(isMainMethod)
                .cloneFact(cloneFact)
                .build();
    }

    private @Nullable PassThroughInfo detectPassThrough(
            MethodTree node,
            BlockTree body,
            TreePath methodPath,
            MethodContext ctx,
            boolean isTestMethod,
            boolean isMainMethod) {
        var ee = ctx.element();
        if (ctx.isOverride()
                || ee.getModifiers().contains(Modifier.SYNCHRONIZED)
                || SymbolKeys.hasAnyAnnotation(ctx.annotations(), BEHAVIORAL_WRAPPER_ANNOTATIONS)
                || isMainMethod
                || isTestMethod
                || body.getStatements().size() != 1) {
            return null;
        }
        var only = body.getStatements().get(0);
        var call = switch (only) {
            case ReturnTree rt when rt.getExpression() instanceof MethodInvocationTree mi -> mi;
            case ExpressionStatementTree est when est.getExpression() instanceof MethodInvocationTree mi -> mi;
            default -> null;
        };
        if (call == null || !forwardsParamsVerbatim(node.getParameters(), call.getArguments())) {
            return null;
        }
        var callPath = new TreePath(new TreePath(new TreePath(methodPath, body), only), call);
        if (!(trees.getElement(callPath) instanceof ExecutableElement targetEe)) {
            return null;
        }
        var tk = symbols.symbolKey(targetEe);
        if (tk == null
                || tk.equals(ctx.selfKey())
                || !isSimplePassThroughReceiver(call.getMethodSelect(), callPath)
                || (isSuperMethodSelect(call.getMethodSelect()) && symbols.isOverriddenBetween(ctx.owner(), targetEe))
                || !sameErasedParamTypes(ee, targetEe)) {
            return null;
        }
        var ownRet = ctx.returnType() != null ? ctx.returnType().fqName() : symbols.erasedTypeName(ee.getReturnType());
        var targetRet = symbols.erasedTypeName(targetEe.getReturnType());
        if (!ownRet.equals(targetRet) && !ownRet.equals("void")) {
            return null;
        }
        var targetName = targetEe.getEnclosingElement() instanceof TypeElement te
                ? te.getSimpleName() + "." + targetEe.getSimpleName()
                : targetEe.getSimpleName().toString();
        var recvField = resolveReceiverField(call.getMethodSelect(), callPath);
        return new PassThroughInfo(tk, targetName, recvField != null ? symbols.symbolKey(recvField) : null);
    }

    private @Nullable String detectFakeImplReason(
            BlockTree body,
            TreePath methodPath,
            MethodContext ctx,
            boolean isTestMethod,
            boolean isMainMethod,
            SourceLocator locator) {
        var stmts = body.getStatements();
        if (isTestMethod
                || isMainMethod
                || ctx.owner().getModifiers().contains(Modifier.ABSTRACT)
                || stmts.size() > 1) {
            return null;
        }
        if (stmts.isEmpty()) {
            return JavaLex.containsTodoMarker(locator.slice(locator.treePos(body)))
                    ? "empty method body with TODO/FIXME comment"
                    : null;
        }
        var st = stmts.get(0);
        if (st instanceof ThrowTree tt && tt.getExpression() instanceof NewClassTree nc) {
            var ncPath = new TreePath(new TreePath(new TreePath(methodPath, body), tt), nc);
            var thrownTm = trees.getTypeMirror(ncPath);
            var thrownFq = thrownTm != null ? symbols.erasedTypeName(thrownTm) : "";
            var thrownDisplay = nc.getIdentifier().toString();
            var thrownSimple = thrownFq.isEmpty()
                    ? SymbolKeys.simpleTreeName(nc.getIdentifier())
                    : SymbolKeys.simpleName(thrownFq);
            var isNie = thrownSimple.equals("NotImplementedError") || thrownSimple.equals("NotImplementedException");
            if (isNie) {
                return "throws " + thrownDisplay + " placeholder";
            }
            var isUoe = thrownFq.equals("java.lang.UnsupportedOperationException")
                    || (thrownFq.isEmpty() && thrownDisplay.endsWith("UnsupportedOperationException"));
            if (isUoe) {
                var ownerSimple = ctx.owner().getSimpleName().toString().toLowerCase(Locale.ROOT);
                var isImmutableOwner = ownerSimple.contains("immutable")
                        || ownerSimple.contains("unmodifiable")
                        || ownerSimple.contains("readonly")
                        || ownerSimple.contains("noop")
                        || ownerSimple.startsWith("empty");
                if (isImmutableOwner) {
                    return null;
                }
                var argLiterals = collectArgStringLiterals(nc.getArguments());
                if (mentionsIntentionalUnsupported(argLiterals)) {
                    return null;
                }
                if (mentionsNotImplemented(argLiterals)
                        || JavaLex.containsTodoMarker(locator.slice(locator.treePos(body)))) {
                    return "throws " + thrownDisplay + " (not implemented)";
                }
                if (!ctx.isOverride() && !SymbolKeys.hasAnnotation(ctx.annotations(), "java.lang.Deprecated")) {
                    return "throws " + thrownDisplay + " placeholder";
                }
            }
        } else if (st instanceof ReturnTree rt
                && isTrivialStubReturn(rt.getExpression())
                && JavaLex.containsTodoMarker(locator.slice(locator.treePos(body)))) {
            return "returns placeholder `" + rt.getExpression() + "` with TODO/FIXME comment";
        }
        return null;
    }

    List<ArgNullability> classifyArgs(
            List<? extends ExpressionTree> args, ExecutableElement callee, TreePath callPath) {
        var argNulls = new ArrayList<ArgNullability>(args.size());
        var params = callee.getParameters();
        var matchParams = params.size() == args.size();
        for (var i = 0; i < args.size(); i++) {
            if (matchParams && params.get(i).asType().getKind().isPrimitive()) {
                argNulls.add(ArgNullability.NON_NULL);
            } else {
                var arg = args.get(i);
                argNulls.add(classifyArgNullability(arg, new TreePath(callPath, arg)));
            }
        }
        return argNulls;
    }

    ArgNullability classifyArgNullability(ExpressionTree expr, @Nullable TreePath exprPath) {
        if (expr instanceof ParenthesizedTree) {
            if (exprPath != null) {
                var unwrapped = AstTrees.unwrapParensPath(exprPath);
                return classifyArgNullability((ExpressionTree) unwrapped.getLeaf(), unwrapped);
            }
            return classifyArgNullability(AstTrees.unwrapParens(expr), null);
        }
        return switch (expr) {
            case LiteralTree lt ->
                lt.getKind() == Tree.Kind.NULL_LITERAL ? ArgNullability.UNKNOWN : ArgNullability.NON_NULL;
            case NewClassTree ignored -> ArgNullability.NON_NULL;
            case NewArrayTree ignored -> ArgNullability.NON_NULL;
            case LambdaExpressionTree ignored -> ArgNullability.NON_NULL;
            case MemberReferenceTree ignored -> ArgNullability.NON_NULL;
            case BinaryTree ignored -> ArgNullability.NON_NULL;
            case UnaryTree ignored -> ArgNullability.NON_NULL;
            case IdentifierTree id when id.getName().contentEquals("this") -> ArgNullability.NON_NULL;
            case MethodInvocationTree mi -> classifyInvocationNullability(mi, exprPath);
            default -> classifyByPath(exprPath);
        };
    }

    private ArgNullability classifyInvocationNullability(MethodInvocationTree mi, @Nullable TreePath exprPath) {
        if (isOptionalOfCall(mi, exprPath)) {
            return ArgNullability.OPTIONAL_OF;
        }
        if (exprPath != null && trees.getElement(exprPath) instanceof ExecutableElement ee) {
            if (ee.getReturnType().getKind().isPrimitive()) return ArgNullability.NON_NULL;
            var owner = SymbolKeys.enclosingTypeFq(ee);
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
        return classifyByPath(exprPath);
    }

    private ArgNullability classifyByPath(@Nullable TreePath exprPath) {
        if (exprPath == null) {
            return ArgNullability.UNKNOWN;
        }
        var tm = trees.getTypeMirror(exprPath);
        if (tm != null && tm.getKind().isPrimitive()) {
            return ArgNullability.NON_NULL;
        }
        if (trees.getElement(exprPath) instanceof VariableElement ve && ve.getKind() == ElementKind.ENUM_CONSTANT) {
            return ArgNullability.NON_NULL;
        }
        return ArgNullability.UNKNOWN;
    }

    private ReturnNullability analyzeReturnNullability(
            @Nullable TypeFact retType, BlockTree body, TreePath methodPath) {
        if (retType == null || retType.isPrimitive() || (!retType.isNullableAnnotated() && !retType.isOptional())) {
            return ReturnNullability.UNKNOWN;
        }
        var returns = new ArrayList<TreePath>();
        AstTrees.scan(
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
                },
                new TreePath(methodPath, body));

        if (returns.isEmpty()) return ReturnNullability.UNKNOWN;
        if (retType.isOptional()) {
            for (var exprPath : returns) {
                var unwrapped = AstTrees.unwrapParensPath(exprPath);
                if (!isOptionalOfCall((ExpressionTree) unwrapped.getLeaf(), unwrapped)) {
                    return ReturnNullability.MAYBE_EMPTY_OPTIONAL;
                }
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
            if (!symbols.erasedTypeName(wp.get(i).asType())
                    .equals(symbols.erasedTypeName(tp.get(i).asType()))) {
                return false;
            }
        }
        return true;
    }

    private @Nullable VariableElement resolveReceiverField(ExpressionTree select, TreePath callPath) {
        if (!(select instanceof MemberSelectTree ms)) return null;
        var recv = ms.getExpression();
        var recvPath = new TreePath(new TreePath(callPath, ms), recv);
        if (trees.getElement(recvPath) instanceof VariableElement ve && ve.getKind() == ElementKind.FIELD) {
            return ve;
        }
        return null;
    }

    private static boolean isSuperMethodSelect(ExpressionTree select) {
        return select instanceof MemberSelectTree ms
                && ms.getExpression() instanceof IdentifierTree id
                && id.getName().contentEquals("super");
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
            return recv instanceof MemberSelectTree inner
                    && inner.getExpression() instanceof IdentifierTree id
                    && id.getName().contentEquals("this");
        }
        return false;
    }

    private static boolean forwardsParamsVerbatim(
            List<? extends VariableTree> params, List<? extends ExpressionTree> args) {
        if (params.size() != args.size()) return false;
        for (var i = 0; i < params.size(); i++) {
            if (!(args.get(i) instanceof IdentifierTree id)
                    || !id.getName().equals(params.get(i).getName())) {
                return false;
            }
        }
        return true;
    }

    private boolean isOptionalOfCall(ExpressionTree expr, @Nullable TreePath exprPath) {
        if (!(expr instanceof MethodInvocationTree mi)) {
            return false;
        }
        if (exprPath != null && trees.getElement(exprPath) instanceof ExecutableElement ee) {
            return ee.getSimpleName().contentEquals("of") && OPTIONAL_TYPES.contains(SymbolKeys.enclosingTypeFq(ee));
        }
        if (mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("of")) {
            var recv = AstTrees.simpleReceiverName(ms.getExpression());
            return recv != null && recv.endsWith("Optional");
        }
        return false;
    }

    private static boolean isTrivialStubReturn(ExpressionTree expr) {
        return expr instanceof LiteralTree || AstTrees.isEmptyCollectionOrOptionalFactory(expr);
    }

    private static List<String> collectArgStringLiterals(List<? extends ExpressionTree> args) {
        var literals = new ArrayList<String>();
        for (var arg : args) {
            CatchAstMatchers.collectStringLiterals(arg, literals);
        }
        return literals;
    }

    private static boolean mentionsIntentionalUnsupported(List<String> literals) {
        for (var s : literals) {
            var lower = s.toLowerCase(Locale.ROOT);
            if (lower.contains("immutable")
                    || lower.contains("unmodifiable")
                    || lower.contains("read-only")
                    || lower.contains("readonly")
                    || lower.contains("don't support")
                    || lower.contains("doesn't support")
                    || lower.contains("does not support")
                    || lower.contains("not supported")
                    || lower.contains("unsupported")) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentionsNotImplemented(List<String> literals) {
        for (var s : literals) {
            var lower = s.toLowerCase(Locale.ROOT);
            if (JavaLex.hasTodoKeyword(s) || lower.contains("unimplemented") || lower.contains("stub")) {
                return true;
            }
        }
        return false;
    }
}
