package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ExecutableElement;
import lombok.RequiredArgsConstructor;

/**
 * Analyzes {@link CatchTree} blocks for {@code silent-exception} and {@code exception-cause-erasure}.
 */
@RequiredArgsConstructor
final class CatchAnalyzer {
    private static final Set<String> MESSAGE_MATCH_METHODS = Set.of(
            "contains", "startsWith", "endsWith", "equals", "equalsIgnoreCase",
            "matches", "indexOf", "lastIndexOf"
    );

    private record PendingMessageMatch(Pos matchPos, String method, String needle, boolean caseInsensitive) {}

    private final Trees trees;
    private final SymbolKeys symbols;

    static ThrowFact extractThrowFact(
            ThrowTree node,
            String fromDeclKey,
            SourceLocator locator
    ) {
        if (!(node.getExpression() instanceof NewClassTree nc)) {
            return null;
        }
        var parts = new ArrayList<String>();
        for (var arg : nc.getArguments()) {
            CatchAstMatchers.collectStringLiterals(arg, parts);
        }
        if (parts.isEmpty()) {
            return null;
        }
        return new ThrowFact(fromDeclKey, locator.treePos(node), parts);
    }

    List<MessageMatchFact> analyzeTryMessageMatches(
            TryTree tryNode,
            TreePath tryPath,
            String fromDeclKey,
            SourceLocator locator
    ) {
        if (tryNode.getCatches().isEmpty()) {
            return List.of();
        }
        var pending = new ArrayList<PendingMessageMatch>();
        for (var ct : tryNode.getCatches()) {
            var param = ct.getParameter();
            var block = ct.getBlock();
            if (param == null || block == null) continue;
            var catchVar = param.getName().toString();
            var messageVars = new TreeSet<String>();
            var caseFoldedVars = new TreeSet<String>();

            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree vt, Void p) {
                    var init = vt.getInitializer();
                    if (init != null && CatchAstMatchers.isExceptionMessageExpr(init, catchVar, messageVars)) {
                        var name = vt.getName().toString();
                        messageVars.add(name);
                        if (CatchAstMatchers.isCaseFolded(init, caseFoldedVars)) {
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

                    ExpressionTree msgExpr = null;
                    String needle = null;
                    boolean caseInsensitive = false;

                    if (MESSAGE_MATCH_METHODS.contains(method) && args.size() == 1) {
                        if ((needle = stringLiteralIfMsg(recv, args.get(0))) != null) {
                            msgExpr = recv;
                        } else if ((method.equals("equals") || method.equals("equalsIgnoreCase"))
                                && (needle = stringLiteralIfMsg(args.get(0), recv)) != null) {
                            msgExpr = args.get(0);
                        }
                        if (msgExpr != null) {
                            caseInsensitive = method.equals("equalsIgnoreCase")
                                    || CatchAstMatchers.isCaseFolded(msgExpr, caseFoldedVars);
                        }
                    } else if (method.equals("equals") && args.size() == 2
                            && CatchAstMatchers.receiverEndsWith(recv, "Objects")) {
                        if ((needle = stringLiteralIfMsg(args.get(0), args.get(1))) != null) {
                            msgExpr = args.get(0);
                        } else if ((needle = stringLiteralIfMsg(args.get(1), args.get(0))) != null) {
                            msgExpr = args.get(1);
                        }
                        if (msgExpr != null) {
                            caseInsensitive = CatchAstMatchers.isCaseFolded(msgExpr, caseFoldedVars);
                        }
                    } else if (method.equals("matches") && args.size() == 2
                            && CatchAstMatchers.receiverEndsWith(recv, "Pattern")) {
                        needle = stringLiteralIfMsg(args.get(1), args.get(0));
                    }

                    if (needle != null && needle.length() >= 2 && CatchAstMatchers.isInBranchingOrCondition(miPath)) {
                        pending.add(new PendingMessageMatch(locator.treePos(mi), method, needle, caseInsensitive));
                    }
                }

                private String stringLiteralIfMsg(ExpressionTree candidateMsg, ExpressionTree candidateLit) {
                    return candidateLit instanceof LiteralTree lt
                            && lt.getValue() instanceof String s
                            && CatchAstMatchers.isExceptionMessageExpr(candidateMsg, catchVar, messageVars)
                            ? s : null;
                }
            }.scan(new TreePath(new TreePath(tryPath, ct), block), null);
        }

        if (pending.isEmpty()) {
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
                var tf = extractThrowFact(tt, fromDeclKey, locator);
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

        var calleeList = List.copyOf(directCallees);
        var results = new ArrayList<MessageMatchFact>(pending.size());
        for (var pm : pending) {
            results.add(new MessageMatchFact(
                    fromDeclKey, pm.matchPos(), pm.method(), pm.needle(), pm.caseInsensitive(),
                    calleeList, directThrows
            ));
        }
        return results;
    }

    CatchFact analyze(
            CatchTree node,
            TreePath catchPath,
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

        var paramPath = new TreePath(catchPath, param);
        List<TreePath> typePaths = param.getType() instanceof UnionTypeTree ut
                ? ut.getTypeAlternatives().stream().map(alt -> new TreePath(paramPath, alt)).toList()
                : List.of(paramPath);
        for (var tp : typePaths) {
            var tm = trees.getTypeMirror(tp);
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
        var causeVars = new TreeSet<String>();
        causeVars.add(varName);

        for (var st : stmts) {
            if (st instanceof VariableTree vt && vt.getInitializer() != null
                    && CatchAstMatchers.referencesIdent(vt.getInitializer(), varName)) {
                causeVars.add(vt.getName().toString());
            }
            if (st instanceof ThrowTree tt) {
                rethrows = true;
                onlyLogs = false;
                var expr = tt.getExpression();
                if (expr instanceof NewClassTree nc) {
                    var thrownPath = new TreePath(new TreePath(new TreePath(catchPath, block), tt), expr);
                    var passesVar = argsPassExceptionOrCause(nc.getArguments(), thrownPath, causeVars);
                    if (!passesVar
                            && !nc.getArguments().isEmpty()
                            && !CatchAstMatchers.containsInitCause(block, varName)) {
                        var thrownTm = trees.getTypeMirror(thrownPath);
                        if (symbols.hasThrowableCauseConstructor(thrownTm)) {
                            erasedThrowPos = locator.treePos(tt);
                            erasedThrownType = symbols.erasedTypeName(thrownTm);
                            erasedUsesMessage = CatchAstMatchers.argsUseExceptionText(nc.getArguments(), varName);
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
                if (CatchAstMatchers.isFallbackReturn(rt.getExpression())) {
                    returnsFallback = true;
                    fallbackText = rt.getExpression() == null ? "void" : rt.getExpression().toString();
                }
            } else if (st instanceof ExpressionStatementTree est) {
                if (CatchAstMatchers.isThreadInterruptCall(est.getExpression())) {
                    restoresInterrupt = true;
                }
                if (CatchAstMatchers.isConsolePrintCall(est.getExpression())) {
                    printsToConsole = true;
                } else if (CatchAstMatchers.isStructuredLogCall(est.getExpression())) {
                    hasLoggingCall = true;
                    if (CatchAstMatchers.passesExceptionObjectToCall(est.getExpression(), causeVars)) {
                        logsExceptionObject = true;
                    }
                } else {
                    onlyLogs = false;
                    if (CatchAstMatchers.referencesIdent(est.getExpression(), varName)) {
                        hasErrorHandlerCall = true;
                    }
                }
            } else {
                onlyLogs = false;
                if (!rethrows || !restoresInterrupt || !hasErrorHandlerCall) {
                    var flags = new boolean[]{rethrows, restoresInterrupt, hasErrorHandlerCall};
                    new TreeScanner<Void, Void>() {
                        @Override
                        public Void scan(Tree tree, Void p) {
                            if (flags[0] && flags[1] && flags[2]) return null;
                            return super.scan(tree, p);
                        }

                        @Override
                        public Void visitThrow(ThrowTree node, Void p) {
                            flags[0] = true;
                            return super.visitThrow(node, p);
                        }

                        @Override
                        public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                            if (!flags[1] && CatchAstMatchers.isThreadInterruptCall(node)) {
                                flags[1] = true;
                            }
                            return super.visitMethodInvocation(node, p);
                        }

                        @Override
                        public Void visitIdentifier(IdentifierTree node, Void p) {
                            if (!flags[2] && node.getName().contentEquals(varName)) {
                                flags[2] = true;
                            }
                            return null;
                        }
                    }.scan(st, null);
                    rethrows = flags[0];
                    restoresInterrupt = flags[1];
                    hasErrorHandlerCall = flags[2];
                }
            }
        }

        if (isInterrupted && !rethrows && !restoresInterrupt
                && CatchAstMatchers.restoresInterruptInEnclosingMethod(catchPath, block)) {
            restoresInterrupt = true;
        }
        if (rethrows) {
            onlyLogs = false;
            returnsFallback = false;
        }
        var inParseProbe = CatchAstMatchers.isParseProbeContext(catchPath, caughtTypes, returnsFallback)
                || CatchAstMatchers.isCloneMethodCatch(catchPath, caughtTypes)
                || (onlyLogs && !printsToConsole && !caughtTypes.isEmpty()
                && caughtTypes.stream().allMatch(CatchAstMatchers.BENIGN_PROBE_EXCEPTIONS::contains));
        var inCleanupOrBoundary = onlyLogs
                && (printsToConsole || !logsExceptionObject)
                && CatchAstMatchers.isCleanupOrBoundaryContext(catchPath);

        return new CatchFact(
                fromDeclKey, locator.treePos(node), caughtTypes, varName,
                isEmpty, emptyHasIntentComment, onlyLogs, hasLoggingCall, logsExceptionObject, printsToConsole,
                returnsFallback, fallbackText, restoresInterrupt,
                rethrows, isInterrupted, erasedThrowPos, erasedThrownType, reWrapsUnchecked,
                inParseProbe, hasErrorHandlerCall, erasedUsesMessage, inCleanupOrBoundary
        );
    }

    private boolean argsPassExceptionOrCause(
            List<? extends ExpressionTree> args,
            TreePath newClassPath,
            Set<String> causeVars
    ) {
        for (var arg : args) {
            if (CatchAstMatchers.isExceptionRef(arg, causeVars)) {
                return true;
            }
            if (CatchAstMatchers.referencesAnyIdent(arg, causeVars)) {
                var argTm = trees.getTypeMirror(new TreePath(newClassPath, arg));
                if (symbols.isSubtypeOf(argTm, "java.lang.Throwable")) {
                    return true;
                }
            }
        }
        return false;
    }
}
