package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import lombok.experimental.UtilityClass;

/**
 * Classifies surrounding catch-site contexts (parse/reflective probes, {@code clone()},
 * pure cleanup blocks, and thread/lifecycle boundaries) for {@link CatchAnalyzer}.
 */
@UtilityClass
final class CatchContextClassifier {
    static final Set<String> BENIGN_PROBE_EXCEPTIONS = Set.of(
            "java.lang.NumberFormatException",
            "java.time.DateTimeException",
            "java.time.format.DateTimeParseException",
            "java.net.URISyntaxException",
            "java.net.MalformedURLException",
            "java.text.ParseException",
            "java.lang.IllegalArgumentException",
            "java.nio.file.NoSuchFileException",
            "java.nio.file.InvalidPathException",
            "java.util.MissingResourceException",
            "java.nio.file.ClosedWatchServiceException",
            "java.nio.channels.ClosedSelectorException",
            "java.io.EOFException",
            "java.io.UTFDataFormatException",
            "java.io.FileNotFoundException",
            "java.lang.ClassNotFoundException",
            "java.lang.NoSuchMethodException",
            "java.lang.NoSuchFieldException",
            "java.nio.charset.IllegalCharsetNameException",
            "java.nio.charset.UnsupportedCharsetException");

    private static final Set<String> REFLECTIVE_PROBE_ANCHORS = Set.of(
            "java.lang.ClassNotFoundException", "java.lang.NoSuchMethodException", "java.lang.NoSuchFieldException");

    private static final Set<String> REFLECTIVE_PROBE_COMPANIONS =
            Set.of("java.lang.IllegalAccessException", "java.lang.SecurityException", "java.lang.LinkageError");

    private static final Set<String> PROBE_METHOD_ONLY_EXCEPTIONS = Set.of(
            "java.lang.IllegalArgumentException", "java.net.UnknownHostException", "java.lang.ArithmeticException");

    private static final Set<String> STRICT_PARSE_EXCEPTIONS = Set.of(
            "java.lang.NumberFormatException",
            "java.time.format.DateTimeParseException",
            "java.net.URISyntaxException",
            "java.net.MalformedURLException",
            "java.text.ParseException",
            "java.nio.file.InvalidPathException");

    private static final Set<String> GENERIC_EXCEPTIONS = Set.of(
            "java.lang.Throwable",
            "java.lang.Exception",
            "java.lang.RuntimeException",
            "java.lang.Error",
            "java.lang.InterruptedException");

    private static final Set<String> CLEANUP_MEMBER_METHODS = Set.of(
            "close",
            "shutdown",
            "shutdownnow",
            "destroy",
            "disconnect",
            "stop",
            "cancel",
            "release",
            "delete",
            "evict",
            "invalidate",
            "flush");

    private static final Set<String> CLEANUP_LIFECYCLE_EXACT =
            Set.of("stop", "main", "onapplicationevent", "onshutdown");

    private static final List<String> CLEANUP_LIFECYCLE_PREFIXES =
            List.of("close", "cleanup", "shutdown", "destroy", "delete", "release", "flush", "evict", "invalidate");

    private static final Set<String> BOUNDARY_METHOD_ANNOTATIONS =
            Set.of("PreDestroy", "Scheduled", "EventListener", "AsyncEventListener", "StartupEvent");

    static boolean isParseProbeContext(TreePath catchPath, List<String> caughtTypes, boolean returnsFallback) {
        if (!returnsFallback || caughtTypes.isEmpty()) {
            return false;
        }
        if (caughtTypes.size() == 1
                && caughtTypes.get(0).equals("java.lang.ClassCastException")
                && isSingleTypeCastTryBlock(catchPath)) {
            return true;
        }
        var hasReflectiveAnchor = caughtTypes.stream().anyMatch(REFLECTIVE_PROBE_ANCHORS::contains);
        var benignType = caughtTypes.stream()
                .allMatch(t -> BENIGN_PROBE_EXCEPTIONS.contains(t)
                        || (hasReflectiveAnchor && REFLECTIVE_PROBE_COMPANIONS.contains(t)));
        var probeMethodBenign = caughtTypes.stream()
                .allMatch(t -> BENIGN_PROBE_EXCEPTIONS.contains(t)
                        || PROBE_METHOD_ONLY_EXCEPTIONS.contains(t)
                        || (hasReflectiveAnchor && REFLECTIVE_PROBE_COMPANIONS.contains(t)));
        var specificNonGeneric = caughtTypes.stream().noneMatch(GENERIC_EXCEPTIONS::contains);
        var enclosing = AstTrees.enclosingMethod(catchPath);
        if (enclosing != null) {
            var name = enclosing.getName().toString().toLowerCase(Locale.ROOT);
            if (name.startsWith("try") && specificNonGeneric) {
                return true;
            }
            if (name.startsWith("is")
                    || name.startsWith("can")
                    || name.startsWith("has")
                    || name.contains("parse")
                    || name.contains("ornull")
                    || name.contains("optional")) {
                return probeMethodBenign;
            }
        }
        return benignType && caughtTypes.stream().noneMatch(PROBE_METHOD_ONLY_EXCEPTIONS::contains);
    }

    static boolean isInvertedParseProbeCatch(TreePath catchPath, List<String> caughtTypes) {
        if (caughtTypes.isEmpty() || !STRICT_PARSE_EXCEPTIONS.containsAll(caughtTypes)) {
            return false;
        }
        var parent = catchPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof TryTree tt)) {
            return false;
        }
        var block = tt.getBlock();
        if (block == null) {
            return false;
        }
        var stmts = block.getStatements();
        if (stmts.isEmpty()) {
            return false;
        }
        var last = stmts.getLast();
        return last instanceof ReturnTree
                || last instanceof BreakTree
                || last instanceof ContinueTree
                || last instanceof ThrowTree;
    }

    static boolean isCloneMethodCatch(TreePath catchPath, List<String> caughtTypes) {
        if (caughtTypes.size() != 1 || !caughtTypes.get(0).equals("java.lang.CloneNotSupportedException")) {
            return false;
        }
        var enclosing = AstTrees.enclosingMethod(catchPath);
        return enclosing != null && enclosing.getName().contentEquals("clone");
    }

    static boolean isPureCleanupContext(TreePath catchPath) {
        var parent = catchPath.getParentPath();
        BlockTree tryBlock = null;
        if (parent != null && parent.getLeaf() instanceof TryTree tt) {
            tryBlock = tt.getBlock();
            if (tryBlock != null && tt.getResources().isEmpty() && isSingleCleanupCallBlock(tryBlock)) {
                return true;
            }
        }
        var hasCleanupCall = tryBlock != null && containsCleanupCall(tryBlock);
        var prev = catchPath.getLeaf();
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof TryTree tt && tt.getFinallyBlock() == prev) {
                return true;
            }
            if (leaf instanceof LambdaExpressionTree || leaf instanceof ClassTree) {
                return false;
            }
            if (leaf instanceof MethodTree mt) {
                if (!hasCleanupCall) {
                    return false;
                }
                var n = mt.getName().toString().toLowerCase(Locale.ROOT);
                return n.startsWith("close") || n.startsWith("cleanup") || n.startsWith("shutdown");
            }
            prev = leaf;
        }
        return false;
    }

    static boolean isCleanupOrBoundaryContext(TreePath catchPath, Trees trees, SymbolKeys symbols) {
        var parent = catchPath.getParentPath();
        if (parent != null && parent.getLeaf() instanceof TryTree tt && tt.getBlock() != null) {
            if (containsCleanupCall(tt.getBlock())) {
                return true;
            }
        }
        var prev = catchPath.getLeaf();
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof TryTree tt && tt.getFinallyBlock() == prev) {
                return true;
            }
            if (leaf instanceof LambdaExpressionTree) {
                return isBoundaryLambda(p, trees, symbols);
            }
            if (leaf instanceof MethodTree mt) {
                var n = mt.getName().toString().toLowerCase(Locale.ROOT);
                if (isCleanupOrLifecycleMethodName(n)
                        || isBoundaryOverride(p, mt, n, trees, symbols)
                        || hasBoundaryMethodAnnotation(mt)) {
                    return true;
                }
                break;
            }
            prev = leaf;
        }
        return false;
    }

    private static boolean isSingleTypeCastTryBlock(TreePath catchPath) {
        var parent = catchPath.getParentPath();
        if (parent == null
                || !(parent.getLeaf() instanceof TryTree tt)
                || !tt.getResources().isEmpty()) {
            return false;
        }
        var tryBlock = tt.getBlock();
        if (tryBlock == null || tryBlock.getStatements().size() != 1) {
            return false;
        }
        return switch (tryBlock.getStatements().get(0)) {
            case ReturnTree rt ->
                rt.getExpression() != null && AstTrees.unwrapParens(rt.getExpression()) instanceof TypeCastTree;
            case ExpressionStatementTree est ->
                est.getExpression() instanceof AssignmentTree at
                        && AstTrees.unwrapParens(at.getExpression()) instanceof TypeCastTree;
            case VariableTree vt ->
                vt.getInitializer() != null && AstTrees.unwrapParens(vt.getInitializer()) instanceof TypeCastTree;
            default -> false;
        };
    }

    private static boolean isBoundaryOverride(
            TreePath methodPath, MethodTree mt, String lowerName, Trees trees, SymbolKeys symbols) {
        if (!mt.getParameters().isEmpty() || (!lowerName.equals("run") && !lowerName.equals("call"))) {
            return false;
        }
        if (!(trees.getElement(methodPath) instanceof ExecutableElement ee)) {
            return false;
        }
        var overridden = symbols.collectOverriddenKeys(ee);
        return overridden.contains("java.lang.Runnable#run()")
                || overridden.contains("java.lang.Thread#run()")
                || overridden.contains("java.util.concurrent.Callable#call()");
    }

    private static boolean isBoundaryLambda(TreePath lambdaPath, Trees trees, SymbolKeys symbols) {
        var lambdaType = trees.getTypeMirror(lambdaPath);
        if (!symbols.isSubtypeOf(lambdaType, "java.lang.Runnable")
                && !symbols.isSubtypeOf(lambdaType, "java.util.concurrent.Callable")) {
            return false;
        }
        var parentPath = lambdaPath.getParentPath();
        while (parentPath != null
                && (parentPath.getLeaf() instanceof ParenthesizedTree
                        || parentPath.getLeaf() instanceof TypeCastTree)) {
            parentPath = parentPath.getParentPath();
        }
        if (parentPath == null) {
            return false;
        }
        var parent = parentPath.getLeaf();
        if (parent instanceof NewClassTree) {
            return symbols.isSubtypeOf(trees.getTypeMirror(parentPath), "java.lang.Thread");
        }
        if (parent instanceof MethodInvocationTree
                && trees.getElement(parentPath) instanceof ExecutableElement ee
                && ee.getEnclosingElement() instanceof TypeElement owner) {
            if (symbols.isSubtypeOf(owner.asType(), "java.util.concurrent.Executor")) {
                return true;
            }
            var ownerFq = owner.getQualifiedName().toString();
            var method = ee.getSimpleName().toString();
            if (ownerFq.equals("java.lang.Thread")
                    || ownerFq.equals("java.lang.Thread.Builder")
                    || ownerFq.startsWith("java.lang.Thread.Builder.")
                    || (ownerFq.equals("java.util.concurrent.CompletableFuture") && method.equals("runAsync"))) {
                return true;
            }
            var ownerLower = owner.getSimpleName().toString().toLowerCase(Locale.ROOT);
            var methodLower = method.toLowerCase(Locale.ROOT);
            return (ownerLower.contains("executor")
                            || ownerLower.contains("scheduler")
                            || ownerLower.contains("threadpool")
                            || ownerLower.contains("threadfactory"))
                    && (methodLower.startsWith("execute")
                            || methodLower.startsWith("submit")
                            || methodLower.startsWith("schedule")
                            || methodLower.startsWith("runtask")
                            || methodLower.startsWith("runasync")
                            || methodLower.startsWith("start"));
        }
        return false;
    }

    private static boolean isCleanupOrLifecycleMethodName(String lowerName) {
        return CLEANUP_LIFECYCLE_EXACT.contains(lowerName)
                || CatchAstMatchers.startsWithAny(lowerName, CLEANUP_LIFECYCLE_PREFIXES);
    }

    private static boolean hasBoundaryMethodAnnotation(MethodTree mt) {
        if (mt.getModifiers() == null) {
            return false;
        }
        for (var a : mt.getModifiers().getAnnotations()) {
            if (BOUNDARY_METHOD_ANNOTATIONS.contains(SymbolKeys.simpleTreeName(a.getAnnotationType()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSingleCleanupCallBlock(BlockTree block) {
        var stmts = block.getStatements();
        return stmts.size() == 1
                && stmts.get(0) instanceof ExpressionStatementTree est
                && est.getExpression() instanceof MethodInvocationTree mi
                && isCleanupCall(mi);
    }

    private static boolean containsCleanupCall(BlockTree block) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                return isCleanupCall(node) ? markFound() : super.visitMethodInvocation(node, p);
            }
        }.matches(block);
    }

    private static boolean isCleanupCall(MethodInvocationTree node) {
        return switch (node.getMethodSelect()) {
            case MemberSelectTree ms -> {
                var lower = ms.getIdentifier().toString().toLowerCase(Locale.ROOT);
                yield CLEANUP_MEMBER_METHODS.contains(lower) || isDeleteMethodName(lower);
            }
            case IdentifierTree id -> {
                var lower = id.getName().toString().toLowerCase(Locale.ROOT);
                yield isDeleteMethodName(lower)
                        || lower.equals("close")
                        || lower.equals("cleanup")
                        || lower.equals("shutdown");
            }
            default -> false;
        };
    }

    private static boolean isDeleteMethodName(String lower) {
        return lower.endsWith("deleteifexists") || lower.endsWith("deletequietly") || lower.endsWith("deletedirectory");
    }
}
