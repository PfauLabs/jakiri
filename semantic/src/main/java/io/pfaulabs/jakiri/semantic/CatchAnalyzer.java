package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import lombok.AccessLevel;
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

    private record TryBodyInfo(List<String> directCallees, List<ThrowFact> directThrows) {}

    private record CaughtTypes(List<String> names, boolean isInterrupted, boolean allUnchecked) {}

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
        return parts.isEmpty() ? null : new ThrowFact(fromDeclKey, locator.treePos(node), parts);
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
            if (param == null || block == null) {
                continue;
            }
            var catchVar = param.getName().toString();
            if (catchVar.isEmpty() || catchVar.equals("_")) {
                continue;
            }
            new CatchMessageMatchScanner(catchVar, locator, pending)
                    .scan(new TreePath(new TreePath(tryPath, ct), block), null);
        }
        if (pending.isEmpty()) {
            return List.of();
        }

        var tryInfo = scanTryBody(tryNode, tryPath, fromDeclKey, locator);
        var results = new ArrayList<MessageMatchFact>(pending.size());
        for (var pm : pending) {
            results.add(new MessageMatchFact(
                    fromDeclKey, pm.matchPos(), pm.method(), pm.needle(), pm.caseInsensitive(),
                    tryInfo.directCallees(), tryInfo.directThrows()
            ));
        }
        return results;
    }

    private TryBodyInfo scanTryBody(
            TryTree tryNode,
            TreePath tryPath,
            String fromDeclKey,
            SourceLocator locator
    ) {
        var directCallees = new TreeSet<String>();
        var directThrows = new ArrayList<ThrowFact>();
        var tryScanner = new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree mi, Void p) {
                recordCallee(getCurrentPath(), directCallees);
                return super.visitMethodInvocation(mi, p);
            }

            @Override
            public Void visitNewClass(NewClassTree nc, Void p) {
                recordCallee(getCurrentPath(), directCallees);
                return super.visitNewClass(nc, p);
            }

            @Override
            public Void visitThrow(ThrowTree tt, Void p) {
                var tf = extractThrowFact(tt, fromDeclKey, locator);
                if (tf != null) {
                    directThrows.add(tf);
                }
                return super.visitThrow(tt, p);
            }
        };
        for (var res : tryNode.getResources()) {
            tryScanner.scan(new TreePath(tryPath, res), null);
        }
        if (tryNode.getBlock() != null) {
            tryScanner.scan(new TreePath(tryPath, tryNode.getBlock()), null);
        }
        return new TryBodyInfo(List.copyOf(directCallees), directThrows);
    }

    private void recordCallee(TreePath path, Set<String> directCallees) {
        if (trees.getElement(path) instanceof ExecutableElement ee) {
            var key = symbols.symbolKey(ee);
            if (key != null) {
                directCallees.add(key);
            }
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class CatchMessageMatchScanner extends TreePathScanner<Void, Void> {
        private final String catchVar;
        private final SourceLocator locator;
        private final List<PendingMessageMatch> pending;
        private final Set<String> messageVars = new TreeSet<>();
        private final Set<String> caseFoldedVars = new TreeSet<>();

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
            if (!(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
                return;
            }
            var method = ms.getIdentifier().toString();
            var args = mi.getArguments();
            var recv = ms.getExpression();

            ExpressionTree msgExpr = null;
            String needle = null;
            var caseInsensitive = false;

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
        var rawVarName = param.getName().toString();
        var varName = rawVarName.isEmpty() ? "_" : rawVarName;
        var caught = resolveCaughtTypes(param, catchPath);
        var state = new CatchBlockState(varName, rawVarName.isEmpty(), block, catchPath, caught.allUnchecked(), locator);
        for (var st : block.getStatements()) {
            state.inspect(st);
        }
        return state.toFact(node, fromDeclKey, caught);
    }

    private CaughtTypes resolveCaughtTypes(VariableTree param, TreePath catchPath) {
        var names = new ArrayList<String>();
        var isInterrupted = false;
        var allUnchecked = true;

        var paramPath = new TreePath(catchPath, param);
        var typePaths = param.getType() instanceof UnionTypeTree ut
                ? ut.getTypeAlternatives().stream().map(alt -> new TreePath(paramPath, alt)).toList()
                : List.of(paramPath);
        for (var tp : typePaths) {
            var tm = trees.getTypeMirror(tp);
            var name = symbols.erasedTypeName(tm);
            if (!name.isEmpty()) {
                names.add(name);
            }
            if (name.equals("java.lang.InterruptedException")) {
                isInterrupted = true;
            }
            if (!symbols.isUncheckedException(tm)) {
                allUnchecked = false;
            }
        }
        return new CaughtTypes(names, isInterrupted, allUnchecked);
    }

    private final class CatchBlockState {
        private final String varName;
        private final boolean unnamedVar;
        private final BlockTree block;
        private final TreePath catchPath;
        private final boolean allUnchecked;
        private final SourceLocator locator;
        private final boolean isEmpty;
        private final boolean emptyHasIntentComment;
        private final Set<String> causeVars = new TreeSet<>();
        private final Set<String> pureLocalVars = new TreeSet<>();

        private boolean restoresInterrupt;
        private boolean rethrows;
        private boolean onlyLogs;
        private boolean hasLoggingCall;
        private boolean logsExceptionObject;
        private boolean printsToConsole;
        private boolean returnsFallback;
        private String fallbackText;
        private Pos erasedThrowPos;
        private String erasedThrownType;
        private boolean erasedUsesMessage;
        private boolean reWrapsUnchecked;
        private boolean hasErrorHandlerCall;

        CatchBlockState(
                String varName,
                boolean unnamedVar,
                BlockTree block,
                TreePath catchPath,
                boolean allUnchecked,
                SourceLocator locator
        ) {
            this.varName = varName;
            this.unnamedVar = unnamedVar;
            this.block = block;
            this.catchPath = catchPath;
            this.allUnchecked = allUnchecked;
            this.locator = locator;
            this.isEmpty = block.getStatements().isEmpty();
            this.onlyLogs = !this.isEmpty;
            this.emptyHasIntentComment = this.isEmpty && hasNonTodoComment(block, locator);
            if (!unnamedVar) {
                this.causeVars.add(varName);
            }
        }

        void inspect(StatementTree st) {
            switch (st) {
                case VariableTree vt -> {
                    onlyLogs = false;
                    recordLocalVariable(vt);
                }
                case ThrowTree tt -> inspectThrow(tt, new TreePath(new TreePath(catchPath, block), tt));
                case ReturnTree rt -> inspectReturn(rt, new TreePath(new TreePath(catchPath, block), rt));
                case ExpressionStatementTree est -> inspectExpressionStatement(
                        est, new TreePath(new TreePath(catchPath, block), est)
                );
                default -> inspectNestedStatement(st);
            }
        }

        private void recordLocalVariable(VariableTree vt) {
            var init = vt.getInitializer();
            var localName = vt.getName().toString();
            if (init == null || localName.isEmpty()) {
                return;
            }
            if (referencesCaughtVar(init)) {
                causeVars.add(localName);
            }
            if (CatchAstMatchers.isPureLocalInitializer(init)) {
                pureLocalVars.add(localName);
            }
        }

        private boolean referencesCaughtVar(Tree tree) {
            return !unnamedVar && CatchAstMatchers.referencesIdent(tree, varName);
        }

        private void inspectThrow(ThrowTree tt, TreePath throwPath) {
            rethrows = true;
            onlyLogs = false;
            var expr = tt.getExpression();
            if (!(expr instanceof NewClassTree nc) || erasedThrowPos != null) {
                return;
            }
            var thrownPath = new TreePath(throwPath, expr);
            var passesVar = argsPassExceptionOrCause(nc.getArguments(), thrownPath, causeVars);
            if (!passesVar && !nc.getArguments().isEmpty()
                    && (unnamedVar || !CatchAstMatchers.containsInitCause(block, varName))) {
                var thrownTm = trees.getTypeMirror(thrownPath);
                if (symbols.hasThrowableCauseConstructor(thrownTm)) {
                    erasedThrowPos = locator.treePos(tt);
                    erasedThrownType = symbols.erasedTypeName(thrownTm);
                    erasedUsesMessage = !unnamedVar && CatchAstMatchers.argsUseExceptionText(nc.getArguments(), varName);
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

        private void inspectReturn(ReturnTree rt, TreePath rtPath) {
            onlyLogs = false;
            var expr = rt.getExpression();
            var exprPath = expr == null ? null : new TreePath(rtPath, expr);
            if (isFallbackReturn(expr, exprPath)) {
                returnsFallback = true;
                fallbackText = expr == null ? "void" : expr.toString();
            }
        }

        private boolean isFallbackReturn(ExpressionTree expr, TreePath exprPath) {
            if (expr == null) {
                return true;
            }
            while (expr instanceof ParenthesizedTree pt) {
                expr = pt.getExpression();
                if (exprPath != null) {
                    exprPath = new TreePath(exprPath, expr);
                }
            }
            if (CatchAstMatchers.isFallbackReturn(expr)) {
                return true;
            }
            if (expr instanceof MethodInvocationTree mi
                    && mi.getArguments().size() == 1
                    && isCompletedFutureOrStageCall(mi, exprPath)) {
                var arg = mi.getArguments().get(0);
                var argPath = exprPath == null ? null : new TreePath(exprPath, arg);
                return isFallbackReturn(arg, argPath);
            }
            return false;
        }

        private boolean isCompletedFutureOrStageCall(MethodInvocationTree mi, TreePath miPath) {
            if (miPath != null
                    && trees.getElement(miPath) instanceof ExecutableElement ee
                    && ee.getEnclosingElement() instanceof TypeElement owner) {
                var method = ee.getSimpleName().toString();
                return owner.getQualifiedName().contentEquals("java.util.concurrent.CompletableFuture")
                        && (method.equals("completedFuture") || method.equals("completedStage"));
            }
            return CatchAstMatchers.isCompletedFutureOrStageCallAst(mi);
        }

        private void inspectExpressionStatement(ExpressionStatementTree est, TreePath estPath) {
            var expr = est.getExpression();
            if (CatchAstMatchers.isThreadInterruptCall(expr)) {
                restoresInterrupt = true;
            }
            if (CatchAstMatchers.isConsolePrintCall(expr)) {
                printsToConsole = true;
            } else if (CatchAstMatchers.isStructuredLogCall(expr)) {
                hasLoggingCall = true;
                if (CatchAstMatchers.passesExceptionObjectToCall(expr, causeVars)) {
                    logsExceptionObject = true;
                }
            } else {
                onlyLogs = false;
                if (isObservableErrorHandlingExpr(expr, new TreePath(estPath, expr))) {
                    hasErrorHandlerCall = true;
                }
            }
        }

        private boolean isObservableErrorHandlingExpr(ExpressionTree expr, TreePath exprPath) {
            if (expr instanceof MethodInvocationTree mi) {
                return isObservableMethodCall(mi, exprPath);
            }
            return referencesCaughtVar(expr);
        }

        private boolean isObservableMethodCall(MethodInvocationTree mi, TreePath miPath) {
            var methodSelect = mi.getMethodSelect();
            var methodName = switch (methodSelect) {
                case MemberSelectTree ms -> ms.getIdentifier().toString();
                case IdentifierTree id -> id.getName().toString();
                default -> "";
            };
            if (CatchAstMatchers.isAlwaysPureMethodName(methodName)) {
                return false;
            }
            TypeElement owner = null;
            if (trees.getElement(miPath) instanceof ExecutableElement ee
                    && ee.getEnclosingElement() instanceof TypeElement te) {
                owner = te;
                if (CatchAstMatchers.isPureJdkMethod(owner.getQualifiedName().toString(), methodName)) {
                    return false;
                }
            } else if (CatchAstMatchers.isPureStaticFactoryCall(mi)) {
                return false;
            }
            if (methodSelect instanceof MemberSelectTree ms
                    && !hasObservableReceiver(ms.getExpression(), new TreePath(new TreePath(miPath, ms), ms.getExpression()))) {
                return false;
            }
            if (!unnamedVar && CatchAstMatchers.argsReferenceAny(mi.getArguments(), causeVars)) {
                return true;
            }
            if (CatchAstMatchers.isNonReportingMutationMethod(methodName)) {
                return false;
            }
            if (owner != null && isNonReportingJdkOwner(owner)) {
                return false;
            }
            if (CatchAstMatchers.isErrorReportingMethodName(methodName)) {
                return true;
            }
            if (owner != null && CatchAstMatchers.isErrorReportingCollaborator(owner.getSimpleName().toString())) {
                return true;
            }
            if (methodSelect instanceof MemberSelectTree ms) {
                var recvName = CatchAstMatchers.immediateReceiverName(ms.getExpression());
                if (recvName != null && CatchAstMatchers.isErrorReportingCollaborator(recvName)) {
                    return true;
                }
            }
            return false;
        }

        private boolean isNonReportingJdkOwner(TypeElement owner) {
            var fq = owner.getQualifiedName().toString();
            if (fq.startsWith("java.io.")
                    || fq.startsWith("java.nio.")
                    || fq.startsWith("java.util.concurrent.locks.")
                    || fq.startsWith("java.util.concurrent.atomic.")) {
                return true;
            }
            var type = owner.asType();
            return symbols.isSubtypeOf(type, "java.util.Collection")
                    || symbols.isSubtypeOf(type, "java.util.Map");
        }

        private boolean hasObservableReceiver(ExpressionTree cur, TreePath curPath) {
            while (true) {
                if (cur instanceof ParenthesizedTree pt) {
                    cur = pt.getExpression();
                    curPath = new TreePath(curPath, cur);
                } else if (cur instanceof MethodInvocationTree innerMi) {
                    var innerSel = innerMi.getMethodSelect();
                    if (innerSel instanceof IdentifierTree) {
                        return true;
                    }
                    if (innerSel instanceof MemberSelectTree innerMs) {
                        cur = innerMs.getExpression();
                        curPath = new TreePath(new TreePath(curPath, innerMs), cur);
                    } else {
                        return false;
                    }
                } else if (cur instanceof MemberSelectTree innerMs) {
                    if (trees.getElement(curPath) instanceof TypeElement) {
                        return true;
                    }
                    cur = innerMs.getExpression();
                    curPath = new TreePath(curPath, cur);
                } else {
                    break;
                }
            }
            if (cur instanceof IdentifierTree id) {
                var name = id.getName().toString();
                if (name.equals("this") || name.equals("super")) {
                    return true;
                }
                if (!unnamedVar && name.equals(varName)) {
                    return false;
                }
                var el = trees.getElement(curPath);
                if (el instanceof TypeElement || el instanceof PackageElement) {
                    return true;
                }
                if (el instanceof VariableElement ve) {
                    if (ve.getKind() == ElementKind.EXCEPTION_PARAMETER) {
                        return false;
                    }
                    if (ve.getKind() == ElementKind.LOCAL_VARIABLE) {
                        return !pureLocalVars.contains(name);
                    }
                    return true;
                }
                return !pureLocalVars.contains(name);
            }
            if (cur instanceof NewClassTree nc) {
                return !CatchAstMatchers.isPureLocalNewClass(nc);
            }
            return cur instanceof ArrayAccessTree;
        }

        private void inspectNestedStatement(StatementTree st) {
            onlyLogs = false;
            var blockPath = new TreePath(catchPath, block);
            new TreePathScanner<Void, Void>() {
                private int nestedScopeDepth;

                @Override
                public Void visitCatch(CatchTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitCatch(node, p);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitLambdaExpression(node, p);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitClass(ClassTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitClass(node, p);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitVariable(VariableTree vt, Void p) {
                    if (nestedScopeDepth == 0) {
                        recordLocalVariable(vt);
                    }
                    return super.visitVariable(vt, p);
                }

                @Override
                public Void visitExpressionStatement(ExpressionStatementTree node, Void p) {
                    var expr = node.getExpression();
                    if (CatchAstMatchers.isConsolePrintCall(expr)) {
                        printsToConsole = true;
                        return null;
                    }
                    if (nestedScopeDepth == 0 && !hasErrorHandlerCall) {
                        if (CatchAstMatchers.isStructuredLogCall(expr)) {
                            hasLoggingCall = true;
                            if (CatchAstMatchers.passesExceptionObjectToCall(expr, causeVars)) {
                                logsExceptionObject = true;
                            }
                            return super.visitExpressionStatement(node, p);
                        }
                        if (isObservableErrorHandlingExpr(expr, new TreePath(getCurrentPath(), expr))) {
                            hasErrorHandlerCall = true;
                        }
                    }
                    return super.visitExpressionStatement(node, p);
                }

                @Override
                public Void visitThrow(ThrowTree node, Void p) {
                    if (nestedScopeDepth == 0) {
                        inspectThrow(node, getCurrentPath());
                    } else {
                        rethrows = true;
                    }
                    return super.visitThrow(node, p);
                }

                @Override
                public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    if (!restoresInterrupt && CatchAstMatchers.isThreadInterruptCall(node)) {
                        restoresInterrupt = true;
                    }
                    return super.visitMethodInvocation(node, p);
                }

                @Override
                public Void visitIdentifier(IdentifierTree node, Void p) {
                    if (!unnamedVar && !hasErrorHandlerCall && node.getName().contentEquals(varName)) {
                        hasErrorHandlerCall = true;
                    }
                    return null;
                }
            }.scan(new TreePath(blockPath, st), null);
        }

        CatchFact toFact(CatchTree node, String fromDeclKey, CaughtTypes caught) {
            if (caught.isInterrupted() && !rethrows && !restoresInterrupt
                    && CatchAstMatchers.restoresInterruptInEnclosingMethod(catchPath, block)) {
                restoresInterrupt = true;
            }
            if (rethrows) {
                onlyLogs = false;
                returnsFallback = false;
            }
            var caughtTypes = caught.names();
            var inParseProbe = CatchAstMatchers.isParseProbeContext(catchPath, caughtTypes, returnsFallback)
                    || CatchAstMatchers.isCloneMethodCatch(catchPath, caughtTypes)
                    || (onlyLogs && !printsToConsole && !caughtTypes.isEmpty()
                    && caughtTypes.stream().allMatch(CatchAstMatchers.BENIGN_PROBE_EXCEPTIONS::contains));
            var inCleanupOrBoundary = onlyLogs
                    && (printsToConsole || !logsExceptionObject)
                    && isCleanupOrBoundaryContext(catchPath);

            return new CatchFact(
                    fromDeclKey, locator.treePos(node), caughtTypes, varName,
                    isEmpty, emptyHasIntentComment, onlyLogs, hasLoggingCall, logsExceptionObject, printsToConsole,
                    returnsFallback, fallbackText, restoresInterrupt,
                    rethrows, caught.isInterrupted(), erasedThrowPos, erasedThrownType, reWrapsUnchecked,
                    inParseProbe, hasErrorHandlerCall, erasedUsesMessage, inCleanupOrBoundary
            );
        }

        private static boolean hasNonTodoComment(BlockTree block, SourceLocator locator) {
            var blockSlice = locator.slice(locator.treePos(block));
            return (blockSlice.contains("//") || blockSlice.contains("/*"))
                    && !MethodBodyAnalyzer.containsTodoMarker(blockSlice);
        }
    }

    private boolean isCleanupOrBoundaryContext(TreePath catchPath) {
        var parent = catchPath.getParentPath();
        if (parent != null && parent.getLeaf() instanceof TryTree tt && tt.getBlock() != null) {
            if (CatchAstMatchers.containsCleanupCall(tt.getBlock())) {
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
                return isBoundaryLambda(p);
            }
            if (leaf instanceof MethodTree mt) {
                var n = mt.getName().toString().toLowerCase(Locale.ROOT);
                if (CatchAstMatchers.isCleanupOrLifecycleMethodName(n)
                        || isBoundaryOverride(p, mt, n)
                        || CatchAstMatchers.hasBoundaryMethodAnnotation(mt)) {
                    return true;
                }
                break;
            }
            prev = leaf;
        }
        return false;
    }

    private boolean isBoundaryOverride(TreePath methodPath, MethodTree mt, String lowerName) {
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

    private boolean isBoundaryLambda(TreePath lambdaPath) {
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
