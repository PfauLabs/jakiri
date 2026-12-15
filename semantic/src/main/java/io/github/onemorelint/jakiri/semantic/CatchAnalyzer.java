package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.github.onemorelint.jakiri.semantic.Facts.CatchFact;
import io.github.onemorelint.jakiri.semantic.Facts.MessageMatchFact;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import io.github.onemorelint.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ExecutableElement;
import lombok.RequiredArgsConstructor;

/**
 * Analyzes {@link CatchTree} blocks for {@code silent-exception} and {@code exception-cause-erasure}.
 */
@RequiredArgsConstructor
final class CatchAnalyzer {
    private static final Set<String> BENIGN_PROBE_EXCEPTIONS = Set.of(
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

    private static final Set<String> MESSAGE_MATCH_METHODS = Set.of(
            "contains", "startsWith", "endsWith", "equals", "equalsIgnoreCase",
            "matches", "indexOf", "lastIndexOf"
    );

    private final Trees trees;
    private final SymbolKeys symbols;

    ThrowFact extractThrowFact(
            ThrowTree node,
            TreePath throwPath,
            String relPath,
            String fromDeclKey,
            SourceLocator locator
    ) {
        if (!(node.getExpression() instanceof NewClassTree nc)) {
            return null;
        }
        var parts = new ArrayList<String>();
        for (var arg : nc.getArguments()) {
            collectStringLiterals(arg, parts);
        }
        if (parts.isEmpty()) {
            return null;
        }
        var tm = trees.getTypeMirror(new TreePath(throwPath, nc));
        var thrownType = symbols.erasedTypeName(tm);
        return new ThrowFact(relPath, fromDeclKey, locator.treePos(node), thrownType, parts);
    }

    List<MessageMatchFact> analyzeTryMessageMatches(
            TryTree tryNode,
            TreePath tryPath,
            String relPath,
            String fromDeclKey,
            SourceLocator locator
    ) {
        if (tryNode.getCatches().isEmpty()) {
            return List.of();
        }
        var directCallees = new TreeSet<String>();
        var directThrows = new ArrayList<ThrowFact>();
        var tryScanner = new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree mi, Void p) {
                if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                    var key = symbols.symbolKey(ee);
                    if (key != null) directCallees.add(key);
                }
                return super.visitMethodInvocation(mi, p);
            }

            @Override
            public Void visitNewClass(NewClassTree nc, Void p) {
                if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                    var key = symbols.symbolKey(ee);
                    if (key != null) directCallees.add(key);
                }
                return super.visitNewClass(nc, p);
            }

            @Override
            public Void visitThrow(ThrowTree tt, Void p) {
                var tf = extractThrowFact(tt, getCurrentPath(), relPath, fromDeclKey, locator);
                if (tf != null) directThrows.add(tf);
                return super.visitThrow(tt, p);
            }
        };
        for (var res : tryNode.getResources()) {
            tryScanner.scan(new TreePath(tryPath, res), null);
        }
        if (tryNode.getBlock() != null) {
            tryScanner.scan(new TreePath(tryPath, tryNode.getBlock()), null);
        }

        var results = new ArrayList<MessageMatchFact>();
        var calleeList = List.copyOf(directCallees);
        for (var ct : tryNode.getCatches()) {
            var param = ct.getParameter();
            var block = ct.getBlock();
            if (param == null || block == null) continue;
            var catchVar = param.getName().toString();
            var catchPos = locator.treePos(ct);
            var messageVars = new TreeSet<String>();
            var caseFoldedVars = new TreeSet<String>();

            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree vt, Void p) {
                    var init = vt.getInitializer();
                    if (init != null && isExceptionMessageExpr(init, catchVar, messageVars)) {
                        var name = vt.getName().toString();
                        messageVars.add(name);
                        if (isCaseFolded(init, caseFoldedVars)) {
                            caseFoldedVars.add(name);
                        }
                    }
                    return super.visitVariable(vt, p);
                }

                @Override
                public Void visitMethodInvocation(MethodInvocationTree mi, Void p) {
                    checkMatchCall(mi, getCurrentPath());
                    return super.visitMethodInvocation(mi, p);
                }

                private void checkMatchCall(MethodInvocationTree mi, TreePath miPath) {
                    if (!(mi.getMethodSelect() instanceof MemberSelectTree ms)) return;
                    var method = ms.getIdentifier().toString();
                    var args = mi.getArguments();
                    var recv = ms.getExpression();

                    String needle = null;
                    boolean caseInsensitive = false;

                    if (MESSAGE_MATCH_METHODS.contains(method) && args.size() == 1) {
                        if (isExceptionMessageExpr(recv, catchVar, messageVars)
                                && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                            needle = s;
                            caseInsensitive = method.equals("equalsIgnoreCase") || isCaseFolded(recv, caseFoldedVars);
                        } else if ((method.equals("equals") || method.equals("equalsIgnoreCase"))
                                && recv instanceof LiteralTree lt && lt.getValue() instanceof String s
                                && isExceptionMessageExpr(args.get(0), catchVar, messageVars)) {
                            needle = s;
                            caseInsensitive = method.equals("equalsIgnoreCase") || isCaseFolded(args.get(0), caseFoldedVars);
                        }
                    } else if (method.equals("equals") && args.size() == 2
                            && recv.toString().endsWith("Objects")) {
                        if (isExceptionMessageExpr(args.get(0), catchVar, messageVars)
                                && args.get(1) instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                            needle = s;
                            caseInsensitive = isCaseFolded(args.get(0), caseFoldedVars);
                        } else if (isExceptionMessageExpr(args.get(1), catchVar, messageVars)
                                && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                            needle = s;
                            caseInsensitive = isCaseFolded(args.get(1), caseFoldedVars);
                        }
                    } else if (method.equals("matches") && args.size() == 2
                            && recv.toString().endsWith("Pattern")
                            && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof String s
                            && isExceptionMessageExpr(args.get(1), catchVar, messageVars)) {
                        needle = s;
                    }

                    if (needle != null && needle.length() >= 2 && isInBranchingOrCondition(miPath)) {
                        results.add(new MessageMatchFact(
                                relPath, fromDeclKey, catchPos, locator.treePos(mi),
                                method, needle, caseInsensitive, calleeList, directThrows
                        ));
                    }
                }
            }.scan(new TreePath(new TreePath(tryPath, ct), block), null);
        }
        return results;
    }

    private static void collectStringLiterals(ExpressionTree expr, List<String> out) {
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

    private static boolean isExceptionMessageExpr(ExpressionTree expr, String catchVar, Set<String> messageVars) {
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

    private static boolean isExceptionRef(ExpressionTree expr, String catchVar) {
        if (expr instanceof ParenthesizedTree pt) return isExceptionRef(pt.getExpression(), catchVar);
        if (expr instanceof IdentifierTree id && id.getName().contentEquals(catchVar)) return true;
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("getCause") && mi.getArguments().isEmpty()) {
            return isExceptionRef(ms.getExpression(), catchVar);
        }
        return false;
    }

    private static boolean isCaseFolded(ExpressionTree expr, Set<String> caseFoldedVars) {
        if (expr instanceof ParenthesizedTree pt) return isCaseFolded(pt.getExpression(), caseFoldedVars);
        if (expr instanceof IdentifierTree id) return caseFoldedVars.contains(id.getName().toString());
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var m = ms.getIdentifier().toString();
            return m.equals("toLowerCase") || m.equals("toUpperCase")
                    || isCaseFolded(ms.getExpression(), caseFoldedVars);
        }
        return false;
    }

    private static boolean isInBranchingOrCondition(TreePath path) {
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

    CatchFact analyze(
            CatchTree node,
            TreePath catchPath,
            String relPath,
            String fromDeclKey,
            SourceLocator locator
    ) {
        var param = node.getParameter();
        var block = node.getBlock();
        if (param == null || block == null) {
            return null;
        }

        var varName = param.getName().toString();
        var caughtTypes = new ArrayList<String>();
        var isInterrupted = false;
        var allUnchecked = true;

        var paramType = param.getType();
        if (paramType instanceof UnionTypeTree ut) {
            for (var alt : ut.getTypeAlternatives()) {
                var tm = trees.getTypeMirror(new TreePath(new TreePath(catchPath, param), alt));
                var name = symbols.erasedTypeName(tm);
                if (!name.isEmpty()) caughtTypes.add(name);
                if (name.equals("java.lang.InterruptedException")) isInterrupted = true;
                if (!symbols.isUncheckedException(tm)) allUnchecked = false;
            }
        } else {
            var tm = trees.getTypeMirror(new TreePath(catchPath, param));
            var name = symbols.erasedTypeName(tm);
            if (!name.isEmpty()) caughtTypes.add(name);
            if (name.equals("java.lang.InterruptedException")) isInterrupted = true;
            if (!symbols.isUncheckedException(tm)) allUnchecked = false;
        }

        var stmts = block.getStatements();
        var isEmpty = stmts.isEmpty();
        var emptyHasIntentComment = false;
        if (isEmpty) {
            var blockSlice = locator.slice(locator.treePos(block));
            if ((blockSlice.contains("//") || blockSlice.contains("/*"))
                    && !MethodBodyAnalyzer.containsTodoMarker(blockSlice)) {
                emptyHasIntentComment = true;
            }
        }
        var restoresInterrupt = false;
        var rethrows = false;
        var onlyLogs = !isEmpty;
        var hasLoggingCall = false;
        var logsExceptionObject = false;
        var printsToConsole = false;
        var returnsFallback = false;
        String fallbackText = null;
        Pos erasedThrowPos = null;
        String erasedThrownType = null;
        var erasedUsesMessage = false;
        var reWrapsUnchecked = false;
        var hasErrorHandlerCall = false;
        var callsInitCause = block.toString().contains(".initCause(" + varName + ")");
        var causeVars = new TreeSet<String>();
        causeVars.add(varName);

        for (var st : stmts) {
            if (st instanceof VariableTree vt && vt.getInitializer() != null
                    && referencesIdent(vt.getInitializer(), varName)) {
                causeVars.add(vt.getName().toString());
            }
            if (st instanceof ThrowTree tt) {
                rethrows = true;
                onlyLogs = false;
                var expr = tt.getExpression();
                if (expr instanceof NewClassTree nc) {
                    var thrownPath = new TreePath(new TreePath(new TreePath(catchPath, block), tt), expr);
                    var passesVar = argsPassExceptionOrCause(nc.getArguments(), thrownPath, causeVars);
                    var usesMessage = argsUseExceptionText(nc.getArguments(), varName);
                    if (!passesVar && !callsInitCause && (usesMessage || !nc.getArguments().isEmpty())) {
                        var thrownTm = trees.getTypeMirror(thrownPath);
                        if (symbols.hasThrowableCauseConstructor(thrownTm)) {
                            erasedThrowPos = locator.treePos(tt);
                            erasedThrownType = symbols.erasedTypeName(thrownTm);
                            erasedUsesMessage = usesMessage;
                        }
                    } else if (passesVar && allUnchecked && nc.getArguments().size() == 1
                            && nc.getArguments().get(0) instanceof IdentifierTree) {
                        var thrownTm = trees.getTypeMirror(thrownPath);
                        if ("java.lang.RuntimeException".equals(symbols.erasedTypeName(thrownTm))) {
                            reWrapsUnchecked = true;
                            erasedThrowPos = locator.treePos(tt);
                            erasedThrownType = "java.lang.RuntimeException";
                        }
                    }
                }
            } else if (st instanceof ReturnTree rt) {
                onlyLogs = false;
                if (isFallbackReturn(rt.getExpression())) {
                    returnsFallback = true;
                    fallbackText = rt.getExpression() == null ? "void" : rt.getExpression().toString();
                }
            } else if (st instanceof ExpressionStatementTree est) {
                if (isThreadInterruptCall(est.getExpression())) {
                    restoresInterrupt = true;
                }
                if (isConsolePrintCall(est.getExpression())) {
                    printsToConsole = true;
                } else if (isStructuredLogCall(est.getExpression())) {
                    hasLoggingCall = true;
                    if (passesExceptionObjectToCall(est.getExpression(), causeVars)) {
                        logsExceptionObject = true;
                    }
                } else {
                    onlyLogs = false;
                    if (referencesIdent(est.getExpression(), varName)) {
                        hasErrorHandlerCall = true;
                    }
                }
            } else {
                onlyLogs = false;
                if (containsThrow(st)) rethrows = true;
                if (containsThreadInterrupt(st)) restoresInterrupt = true;
                if (referencesIdent(st, varName)) hasErrorHandlerCall = true;
            }
        }

        if (isInterrupted && !rethrows && !restoresInterrupt && restoresInterruptInEnclosingMethod(catchPath, block)) {
            restoresInterrupt = true;
        }
        if (rethrows) {
            onlyLogs = false;
            returnsFallback = false;
        }
        var inParseProbe = isParseProbeContext(catchPath, caughtTypes, returnsFallback)
                || isCloneMethodCatch(catchPath, caughtTypes)
                || (onlyLogs && !printsToConsole && !caughtTypes.isEmpty()
                && caughtTypes.stream().allMatch(BENIGN_PROBE_EXCEPTIONS::contains));
        var inCleanupOrBoundary = isCleanupOrBoundaryContext(catchPath);

        return new CatchFact(
                relPath, fromDeclKey, locator.treePos(node), caughtTypes, varName,
                isEmpty, emptyHasIntentComment, onlyLogs, hasLoggingCall, logsExceptionObject, printsToConsole,
                returnsFallback, fallbackText, restoresInterrupt,
                rethrows, isInterrupted, erasedThrowPos, erasedThrownType, reWrapsUnchecked,
                inParseProbe, hasErrorHandlerCall, erasedUsesMessage, inCleanupOrBoundary
        );
    }

    private static boolean isCleanupOrBoundaryContext(TreePath catchPath) {
        var parent = catchPath.getParentPath();
        if (parent != null && parent.getLeaf() instanceof TryTree tt && tt.getBlock() != null) {
            var tryText = tt.getBlock().toString().toLowerCase(Locale.ROOT);
            if (tryText.contains(".close(") || tryText.contains(".shutdown(") || tryText.contains(".shutdownnow(")
                    || tryText.contains(".destroy(") || tryText.contains(".disconnect(")
                    || tryText.contains(".stop(") || tryText.contains(".cancel(") || tryText.contains(".release(")
                    || tryText.contains(".delete(") || tryText.contains("deleteifexists(")
                    || tryText.contains("deletequietly(") || tryText.contains("deletedirectory(")
                    || tryText.contains(".evict(") || tryText.contains(".invalidate(") || tryText.contains(".flush(")) {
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
                if (n.equals("close") || n.equals("shutdown") || n.equals("destroy") || n.equals("stop")
                        || n.equals("run") || n.equals("main") || n.equals("onapplicationevent")
                        || n.equals("onshutdown") || n.startsWith("close") || n.startsWith("cleanup")
                        || n.startsWith("shutdown") || n.startsWith("destroy")
                        || n.startsWith("delete") || n.startsWith("release")
                        || n.startsWith("flush") || n.startsWith("evict") || n.startsWith("invalidate")) {
                    return true;
                }
                if (mt.getModifiers() != null) {
                    for (var a : mt.getModifiers().getAnnotations()) {
                        var an = SymbolKeys.simpleName(a.getAnnotationType().toString());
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

    private static boolean referencesIdent(Tree tree, String varName) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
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

    private static boolean isParseProbeContext(TreePath catchPath, List<String> caughtTypes, boolean returnsFallback) {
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

    private boolean argsPassExceptionOrCause(
            List<? extends ExpressionTree> args,
            TreePath newClassPath,
            Set<String> causeVars
    ) {
        for (var arg : args) {
            if (arg instanceof IdentifierTree id && causeVars.contains(id.getName().toString())) {
                return true;
            }
            if (arg instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                    && ms.getIdentifier().contentEquals("getCause")
                    && ms.getExpression() instanceof IdentifierTree id
                    && causeVars.contains(id.getName().toString())) {
                return true;
            }
            if (referencesAnyIdent(arg, causeVars)) {
                var argTm = trees.getTypeMirror(new TreePath(newClassPath, arg));
                if (symbols.isSubtypeOf(argTm, "java.lang.Throwable")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean referencesAnyIdent(Tree tree, Set<String> names) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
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

    private static boolean argsUseExceptionText(List<? extends ExpressionTree> args, String varName) {
        for (var arg : args) {
            if (referencesIdent(arg, varName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFallbackReturn(ExpressionTree expr) {
        if (expr == null || expr.getKind() == Tree.Kind.NULL_LITERAL) return true;
        if (expr instanceof LiteralTree lt) {
            var v = lt.getValue();
            return Boolean.FALSE.equals(v) || Integer.valueOf(0).equals(v)
                    || Long.valueOf(0L).equals(v) || "".equals(v);
        }
        return MethodBodyAnalyzer.isTrivialStubReturn(expr);
    }

    private static boolean restoresInterruptInEnclosingMethod(TreePath catchPath, BlockTree catchBlock) {
        // Recognizes the uninterruptible-loop idiom: catch records `interrupted = true` / `wasInterrupted.set(true)`
        // and the enclosing method restores `Thread.currentThread().interrupt()` in finally / after the loop.
        var catchText = catchBlock.toString().toLowerCase(Locale.ROOT);
        if (!catchText.contains("interrupt")) {
            return false;
        }
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt && mt.getBody() != null) {
                return containsThreadInterrupt(mt.getBody());
            }
        }
        return false;
    }

    private static boolean isCloneMethodCatch(TreePath catchPath, List<String> caughtTypes) {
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

    private static boolean isConsolePrintCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)) return false;
        var text = mi.getMethodSelect().toString().toLowerCase(Locale.ROOT);
        return text.endsWith(".printstacktrace")
                || text.startsWith("system.err.")
                || text.startsWith("system.out.");
    }

    private static boolean isStructuredLogCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)) return false;
        var text = mi.getMethodSelect().toString().toLowerCase(Locale.ROOT);
        return text.contains("log.")
                || text.contains("logger.")
                || text.contains(".atinfo(")
                || text.contains(".atwarn(")
                || text.contains(".aterror(")
                || text.contains(".atdebug(")
                || text.contains(".attrace(");
    }

    private static boolean passesExceptionObjectToCall(ExpressionTree expr, Set<String> causeVars) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                for (var arg : node.getArguments()) {
                    if (arg instanceof IdentifierTree id && causeVars.contains(id.getName().toString())) {
                        found[0] = true;
                    } else if (arg instanceof MethodInvocationTree nested
                            && nested.getMethodSelect() instanceof MemberSelectTree ms
                            && ms.getIdentifier().contentEquals("getCause")
                            && ms.getExpression() instanceof IdentifierTree id
                            && causeVars.contains(id.getName().toString())) {
                        found[0] = true;
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(expr, null);
        return found[0];
    }

    private static boolean isThreadInterruptCall(ExpressionTree expr) {
        return expr instanceof MethodInvocationTree mi
                && mi.getMethodSelect().toString().equals("Thread.currentThread().interrupt");
    }

    private static boolean containsThrow(StatementTree st) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitThrow(ThrowTree node, Void p) {
                found[0] = true;
                return null;
            }
        }.scan(st, null);
        return found[0];
    }

    private static boolean containsThreadInterrupt(StatementTree st) {
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (isThreadInterruptCall(node)) found[0] = true;
                return super.visitMethodInvocation(node, p);
            }
        }.scan(st, null);
        return found[0];
    }
}
