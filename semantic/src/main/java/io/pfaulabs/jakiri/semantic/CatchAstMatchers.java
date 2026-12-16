package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure AST matching and inspection helpers shared by {@link CatchAnalyzer}.
 */
final class CatchAstMatchers {
    static final Set<String> BENIGN_PROBE_EXCEPTIONS = Set.of(
            "java.lang.NumberFormatException",
            "java.time.DateTimeException",
            "java.time.format.DateTimeParseException",
            "java.net.URISyntaxException",
            "java.net.MalformedURLException",
            "java.text.ParseException",
            "java.lang.IllegalArgumentException",
            "java.nio.file.NoSuchFileException",
            "java.io.FileNotFoundException",
            "java.lang.ClassNotFoundException",
            "java.lang.NoSuchMethodException",
            "java.lang.NoSuchFieldException"
    );

    private static final Set<String> GENERIC_EXCEPTIONS = Set.of(
            "java.lang.Throwable",
            "java.lang.Exception",
            "java.lang.RuntimeException",
            "java.lang.Error",
            "java.lang.InterruptedException"
    );

    private static final Set<String> CLEANUP_MEMBER_METHODS = Set.of(
            "close", "shutdown", "shutdownnow", "destroy", "disconnect",
            "stop", "cancel", "release", "delete", "evict", "invalidate", "flush"
    );

    private static final Set<String> FLUENT_LOG_METHODS = Set.of(
            "atinfo", "atwarn", "aterror", "atdebug", "attrace"
    );

    private CatchAstMatchers() {}

    static boolean receiverEndsWith(ExpressionTree recv, String suffix) {
        if (recv instanceof IdentifierTree id) {
            return id.getName().toString().endsWith(suffix);
        }
        if (recv instanceof MemberSelectTree ms) {
            return ms.getIdentifier().toString().endsWith(suffix);
        }
        return false;
    }

    static void collectStringLiterals(ExpressionTree expr, List<String> out) {
        if (expr == null) return;
        switch (expr) {
            case LiteralTree lt -> {
                if (lt.getValue() instanceof String s && !s.isEmpty()) out.add(s);
            }
            case BinaryTree bt -> {
                if (bt.getKind() == Tree.Kind.PLUS) {
                    collectStringLiterals(bt.getLeftOperand(), out);
                    collectStringLiterals(bt.getRightOperand(), out);
                }
            }
            case ParenthesizedTree pt -> collectStringLiterals(pt.getExpression(), out);
            case MethodInvocationTree mi -> {
                // String.format("rate limited: %s", id) / "...".formatted(id)
                if (mi.getMethodSelect() instanceof MemberSelectTree ms) {
                    var m = ms.getIdentifier().toString();
                    if (m.equals("format") && !mi.getArguments().isEmpty()) {
                        collectStringLiterals(mi.getArguments().get(0), out);
                    } else if (m.equals("formatted")) {
                        collectStringLiterals(ms.getExpression(), out);
                    }
                }
            }
            default -> {}
        }
    }

    static boolean isExceptionMessageExpr(ExpressionTree expr, String catchVar, Set<String> messageVars) {
        if (expr == null) return false;
        if (expr instanceof ParenthesizedTree pt) {
            return isExceptionMessageExpr(pt.getExpression(), catchVar, messageVars);
        }
        if (expr instanceof IdentifierTree id) {
            return messageVars.contains(id.getName().toString());
        }
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var m = ms.getIdentifier().toString();
            var recv = ms.getExpression();
            if ((m.equals("getMessage") || m.equals("getLocalizedMessage") || m.equals("toString"))
                    && mi.getArguments().isEmpty()
                    && isExceptionRef(recv, catchVar)) {
                return true;
            }
            if ((m.equals("toLowerCase") || m.equals("toUpperCase") || m.equals("trim") || m.equals("strip"))
                    && isExceptionMessageExpr(recv, catchVar, messageVars)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExceptionRef(ExpressionTree expr, String varName) {
        if (expr instanceof ParenthesizedTree pt) return isExceptionRef(pt.getExpression(), varName);
        if (expr instanceof IdentifierTree id && id.getName().contentEquals(varName)) return true;
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("getCause") && mi.getArguments().isEmpty()) {
            return isExceptionRef(ms.getExpression(), varName);
        }
        return false;
    }

    static boolean isExceptionRef(ExpressionTree expr, Set<String> vars) {
        if (expr instanceof ParenthesizedTree pt) return isExceptionRef(pt.getExpression(), vars);
        if (expr instanceof IdentifierTree id && vars.contains(id.getName().toString())) return true;
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("getCause") && mi.getArguments().isEmpty()) {
            return isExceptionRef(ms.getExpression(), vars);
        }
        return false;
    }

    static boolean isCaseFolded(ExpressionTree expr, Set<String> caseFoldedVars) {
        if (expr instanceof ParenthesizedTree pt) return isCaseFolded(pt.getExpression(), caseFoldedVars);
        if (expr instanceof IdentifierTree id) return caseFoldedVars.contains(id.getName().toString());
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var m = ms.getIdentifier().toString();
            return m.equals("toLowerCase") || m.equals("toUpperCase")
                    || isCaseFolded(ms.getExpression(), caseFoldedVars);
        }
        return false;
    }

    static boolean isInBranchingOrCondition(TreePath path) {
        for (var p = path.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof IfTree || leaf instanceof ConditionalExpressionTree
                    || leaf instanceof WhileLoopTree || leaf instanceof DoWhileLoopTree
                    || leaf instanceof ReturnTree || leaf instanceof VariableTree) {
                return true;
            }
            if (leaf instanceof ExpressionStatementTree || leaf instanceof BlockTree) {
                return false;
            }
        }
        return false;
    }

    static boolean isCleanupOrBoundaryContext(TreePath catchPath) {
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
                return true;
            }
            if (leaf instanceof MethodTree mt) {
                var n = mt.getName().toString().toLowerCase(Locale.ROOT);
                if (n.equals("stop")
                        || n.equals("run") || n.equals("main") || n.equals("onapplicationevent")
                        || n.equals("onshutdown") || n.startsWith("close") || n.startsWith("cleanup")
                        || n.startsWith("shutdown") || n.startsWith("destroy")
                        || n.startsWith("delete") || n.startsWith("release")
                        || n.startsWith("flush") || n.startsWith("evict") || n.startsWith("invalidate")) {
                    return true;
                }
                if (mt.getModifiers() != null) {
                    for (var a : mt.getModifiers().getAnnotations()) {
                        var an = SymbolKeys.simpleTreeName(a.getAnnotationType());
                        if (an.equals("PreDestroy") || an.equals("Scheduled") || an.equals("EventListener")
                                || an.equals("AsyncEventListener") || an.equals("StartupEvent")) {
                            return true;
                        }
                    }
                }
                break;
            }
            prev = leaf;
        }
        return false;
    }

    private static boolean containsCleanupCall(BlockTree block) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var sel = node.getMethodSelect();
                if (sel instanceof MemberSelectTree ms) {
                    var name = ms.getIdentifier();
                    var lower = name.toString().toLowerCase(Locale.ROOT);
                    if (CLEANUP_MEMBER_METHODS.contains(lower)
                            || lower.endsWith("deleteifexists")
                            || lower.endsWith("deletequietly")
                            || lower.endsWith("deletedirectory")) {
                        found[0] = true;
                        return null;
                    }
                } else if (sel instanceof IdentifierTree id) {
                    var lower = id.getName().toString().toLowerCase(Locale.ROOT);
                    if (lower.endsWith("deleteifexists")
                            || lower.endsWith("deletequietly")
                            || lower.endsWith("deletedirectory")) {
                        found[0] = true;
                        return null;
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(block, null);
        return found[0];
    }

    static boolean containsInitCause(BlockTree block, String varName) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && ms.getIdentifier().contentEquals("initCause")
                        && node.getArguments().size() == 1
                        && node.getArguments().get(0) instanceof IdentifierTree id
                        && id.getName().contentEquals(varName)) {
                    found[0] = true;
                    return null;
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(block, null);
        return found[0];
    }

    static boolean referencesIdent(Tree tree, String varName) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                if (node.getName().contentEquals(varName)) {
                    found[0] = true;
                }
                return null;
            }
        }.scan(tree, null);
        return found[0];
    }

    static boolean isParseProbeContext(TreePath catchPath, List<String> caughtTypes, boolean returnsFallback) {
        if (!returnsFallback) return false;
        var benignType = !caughtTypes.isEmpty() && caughtTypes.stream().allMatch(BENIGN_PROBE_EXCEPTIONS::contains);
        var specificNonGeneric = !caughtTypes.isEmpty() && caughtTypes.stream().noneMatch(GENERIC_EXCEPTIONS::contains);
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                var name = mt.getName().toString().toLowerCase(Locale.ROOT);
                if (name.startsWith("try") && specificNonGeneric) {
                    return true;
                }
                if (name.startsWith("is") || name.startsWith("can")
                        || name.contains("parse") || name.contains("ornull") || name.contains("optional")) {
                    return benignType;
                }
                break;
            }
        }
        return benignType && caughtTypes.stream().noneMatch(t -> t.equals("java.lang.IllegalArgumentException"));
    }

    static boolean referencesAnyIdent(Tree tree, Set<String> names) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                if (names.contains(node.getName().toString())) {
                    found[0] = true;
                }
                return null;
            }
        }.scan(tree, null);
        return found[0];
    }

    static boolean argsUseExceptionText(List<? extends ExpressionTree> args, String varName) {
        for (var arg : args) {
            if (referencesIdent(arg, varName)) {
                return true;
            }
        }
        return false;
    }

    static boolean isFallbackReturn(ExpressionTree expr) {
        if (expr == null || expr.getKind() == Tree.Kind.NULL_LITERAL) return true;
        if (expr instanceof LiteralTree lt) {
            var v = lt.getValue();
            return Boolean.FALSE.equals(v) || Integer.valueOf(0).equals(v)
                    || Long.valueOf(0L).equals(v) || "".equals(v);
        }
        return MethodBodyAnalyzer.isTrivialStubReturn(expr);
    }

    static boolean restoresInterruptInEnclosingMethod(TreePath catchPath, BlockTree catchBlock) {
        // Recognizes the uninterruptible-loop idiom: catch records `interrupted = true` / `wasInterrupted.set(true)`
        // and the enclosing method restores `Thread.currentThread().interrupt()` in finally / after the loop.
        if (!mentionsInterrupt(catchBlock)) {
            return false;
        }
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt && mt.getBody() != null) {
                return containsThreadInterrupt(mt.getBody());
            }
        }
        return false;
    }

    private static boolean mentionsInterrupt(BlockTree block) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                if (containsIgnoreCase(node.getName(), "interrupt")) {
                    found[0] = true;
                }
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void p) {
                if (containsIgnoreCase(node.getIdentifier(), "interrupt")) {
                    found[0] = true;
                    return null;
                }
                return super.visitMemberSelect(node, p);
            }

            @Override
            public Void visitVariable(VariableTree node, Void p) {
                if (containsIgnoreCase(node.getName(), "interrupt")) {
                    found[0] = true;
                    return null;
                }
                return super.visitVariable(node, p);
            }

            @Override
            public Void visitLiteral(LiteralTree node, Void p) {
                if (node.getValue() instanceof String s && containsIgnoreCase(s, "interrupt")) {
                    found[0] = true;
                }
                return null;
            }
        }.scan(block, null);
        return found[0];
    }

    static boolean isCloneMethodCatch(TreePath catchPath, List<String> caughtTypes) {
        if (caughtTypes.size() != 1 || !caughtTypes.get(0).equals("java.lang.CloneNotSupportedException")) {
            return false;
        }
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                return mt.getName().contentEquals("clone");
            }
        }
        return false;
    }

    static boolean isConsolePrintCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        if (ms.getIdentifier().toString().equalsIgnoreCase("printStackTrace")) {
            return true;
        }
        ExpressionTree cur = ms.getExpression();
        while (true) {
            if (cur instanceof MemberSelectTree inner) {
                if (inner.getExpression() instanceof IdentifierTree id) {
                    if (id.getName().toString().equalsIgnoreCase("System")) {
                        var field = inner.getIdentifier().toString();
                        return field.equalsIgnoreCase("err") || field.equalsIgnoreCase("out");
                    }
                    return false;
                }
                cur = inner.getExpression();
            } else if (cur instanceof MethodInvocationTree innerCall) {
                cur = innerCall.getMethodSelect();
            } else {
                return false;
            }
        }
    }

    static boolean isStructuredLogCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)) return false;
        ExpressionTree cur = mi.getMethodSelect();
        while (cur != null) {
            if (cur instanceof MemberSelectTree ms) {
                var recv = ms.getExpression();
                if (recv instanceof IdentifierTree id
                        && (endsWithIgnoreCase(id.getName(), "log") || endsWithIgnoreCase(id.getName(), "logger"))) {
                    return true;
                }
                if (recv instanceof MemberSelectTree recvMs
                        && (endsWithIgnoreCase(recvMs.getIdentifier(), "log")
                        || endsWithIgnoreCase(recvMs.getIdentifier(), "logger"))) {
                    return true;
                }
                cur = recv;
            } else if (cur instanceof MethodInvocationTree innerCall) {
                if (innerCall.getMethodSelect() instanceof MemberSelectTree innerMs) {
                    var m = innerMs.getIdentifier().toString().toLowerCase(Locale.ROOT);
                    if (FLUENT_LOG_METHODS.contains(m)) {
                        return true;
                    }
                }
                cur = innerCall.getMethodSelect();
            } else {
                break;
            }
        }
        return false;
    }

    static boolean passesExceptionObjectToCall(ExpressionTree expr, Set<String> causeVars) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                for (var arg : node.getArguments()) {
                    if (isExceptionRef(arg, causeVars)) {
                        found[0] = true;
                        return null;
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(expr, null);
        return found[0];
    }

    static boolean isThreadInterruptCall(ExpressionTree expr) {
        return expr instanceof MethodInvocationTree mi
                && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("interrupt")
                && ms.getExpression() instanceof MethodInvocationTree curThread
                && curThread.getArguments().isEmpty()
                && curThread.getMethodSelect() instanceof MemberSelectTree ctMs
                && ctMs.getIdentifier().contentEquals("currentThread")
                && ctMs.getExpression() instanceof IdentifierTree id
                && id.getName().contentEquals("Thread");
    }

    private static boolean containsThreadInterrupt(StatementTree st) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (isThreadInterruptCall(node)) {
                    found[0] = true;
                    return null;
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(st, null);
        return found[0];
    }

    private static boolean containsIgnoreCase(CharSequence haystack, String lowerNeedle) {
        int nLen = lowerNeedle.length();
        int limit = haystack.length() - nLen;
        if (limit < 0) return false;
        char first = lowerNeedle.charAt(0);
        for (int i = 0; i <= limit; i++) {
            if (toLowerAscii(haystack.charAt(i)) == first) {
                boolean match = true;
                for (int j = 1; j < nLen; j++) {
                    if (toLowerAscii(haystack.charAt(i + j)) != lowerNeedle.charAt(j)) {
                        match = false;
                        break;
                    }
                }
                if (match) return true;
            }
        }
        return false;
    }

    private static boolean endsWithIgnoreCase(CharSequence text, String lowerSuffix) {
        int sLen = lowerSuffix.length();
        int tLen = text.length();
        if (tLen < sLen) return false;
        int offset = tLen - sLen;
        for (int i = 0; i < sLen; i++) {
            if (toLowerAscii(text.charAt(offset + i)) != lowerSuffix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static char toLowerAscii(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c;
    }
}
