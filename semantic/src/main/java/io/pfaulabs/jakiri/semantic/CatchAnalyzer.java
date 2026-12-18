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
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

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

    static @Nullable ThrowFact extractThrowFact(
            ThrowTree node,
            @Nullable String fromDeclKey,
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
            @Nullable String fromDeclKey,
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
        return List.copyOf(results);
    }

    private TryBodyInfo scanTryBody(
            TryTree tryNode,
            TreePath tryPath,
            @Nullable String fromDeclKey,
            SourceLocator locator
    ) {
        var directCallees = new TreeSet<String>();
        var directThrows = new ArrayList<ThrowFact>();
        var tryScanner = new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree mi, Void p) {
                recordCallee(getCurrentPath(), directCallees);
                return super.visitMethodInvocation(mi, null);
            }

            @Override
            public Void visitNewClass(NewClassTree nc, Void p) {
                recordCallee(getCurrentPath(), directCallees);
                return super.visitNewClass(nc, null);
            }

            @Override
            public Void visitThrow(ThrowTree tt, Void p) {
                var tf = extractThrowFact(tt, fromDeclKey, locator);
                if (tf != null) {
                    directThrows.add(tf);
                }
                return super.visitThrow(tt, null);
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
            return super.visitVariable(vt, null);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree mi, Void p) {
            checkMatchCall(mi, getCurrentPath());
            return super.visitMethodInvocation(mi, null);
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

        private @Nullable String stringLiteralIfMsg(ExpressionTree candidateMsg, ExpressionTree candidateLit) {
            return candidateLit instanceof LiteralTree lt
                    && lt.getValue() instanceof String s
                    && CatchAstMatchers.isExceptionMessageExpr(candidateMsg, catchVar, messageVars)
                    ? s : null;
        }
    }

    @Nullable CatchFact analyze(
            CatchTree node,
            TreePath catchPath,
            @Nullable String fromDeclKey,
            SourceLocator locator
    ) {
        var param = node.getParameter();
        var block = node.getBlock();
        if (param == null || block == null) {
            return null;
        }
        var rawVarName = param.getName().toString();
        var unnamedVar = rawVarName.isEmpty() || rawVarName.equals("_");
        var varName = unnamedVar ? "_" : rawVarName;
        var paramPath = new TreePath(catchPath, param);
        var caught = resolveCaughtTypes(param, paramPath);
        var catchEl = unnamedVar ? null : trees.getElement(paramPath);
        var state = new CatchBlockState(
                varName, unnamedVar, catchEl, block, catchPath, caught.allUnchecked(), locator
        );
        for (var st : block.getStatements()) {
            state.inspect(st);
        }
        return state.toFact(node, fromDeclKey, caught);
    }

    private CaughtTypes resolveCaughtTypes(VariableTree param, TreePath paramPath) {
        var names = new ArrayList<String>();
        var isInterrupted = false;
        var allUnchecked = true;

        List<TreePath> typePaths;
        if (param.getType() instanceof UnionTypeTree ut) {
            var unionPath = new TreePath(paramPath, ut);
            typePaths = ut.getTypeAlternatives().stream()
                    .map(alt -> new TreePath(unionPath, alt))
                    .toList();
        } else {
            typePaths = List.of(paramPath);
        }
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

    /**
     * Tracks variables by resolved {@link Element} identity so shadowed nested locals do not collide,
     * falling back to identifier name only when {@code trees.getElement} returns {@code null}.
     */
    private final class VarSet {
        private final Set<Element> elements = new HashSet<>();
        private final Set<String> fallbackNames = new HashSet<>();

        void add(@Nullable Element el, String name) {
            if (el != null) {
                elements.add(el);
            } else if (!name.isEmpty()) {
                fallbackNames.add(name);
            }
        }

        boolean isEmpty() {
            return elements.isEmpty() && fallbackNames.isEmpty();
        }

        boolean matchesIdent(TreePath identPath, IdentifierTree id) {
            var el = identPath != null ? trees.getElement(identPath) : null;
            if (el != null) {
                return elements.contains(el);
            }
            return fallbackNames.contains(id.getName().toString());
        }
    }

    private final class CatchBlockState {
        private final String varName;
        private final boolean unnamedVar;
        private final BlockTree block;
        private final TreePath catchPath;
        private final TreePath blockPath;
        private final boolean allUnchecked;
        private final SourceLocator locator;
        private final boolean isEmpty;
        private final boolean emptyHasIntentComment;
        private final VarSet caughtVarSet = new VarSet();
        private final VarSet causeVars = new VarSet();
        private final VarSet pureLocalVars = new VarSet();

        private int statementCount;
        private int nonLogStatementCount;
        private boolean restoresInterrupt;
        private boolean rethrows;
        private boolean hasLoggingCall;
        private boolean logsExceptionObject;
        private boolean printsToConsole;
        private boolean returnsFallback;
        private @Nullable String fallbackText;
        private @Nullable Pos erasedThrowPos;
        private @Nullable String erasedThrownType;
        private boolean erasedUsesMessage;
        private boolean reWrapsUnchecked;
        private boolean hasErrorHandlerCall;

        CatchBlockState(
                String varName,
                boolean unnamedVar,
                @Nullable Element catchEl,
                BlockTree block,
                TreePath catchPath,
                boolean allUnchecked,
                SourceLocator locator
        ) {
            this.varName = varName;
            this.unnamedVar = unnamedVar;
            this.block = block;
            this.catchPath = catchPath;
            this.blockPath = new TreePath(catchPath, block);
            this.allUnchecked = allUnchecked;
            this.locator = locator;
            this.isEmpty = block.getStatements().isEmpty();
            this.emptyHasIntentComment = this.isEmpty && hasNonTodoComment(block, locator);
            if (!unnamedVar) {
                this.caughtVarSet.add(catchEl, varName);
                this.causeVars.add(catchEl, varName);
            }
        }

        void inspect(StatementTree st) {
            statementCount++;
            var stPath = new TreePath(blockPath, st);
            switch (st) {
                case VariableTree vt -> {
                    nonLogStatementCount++;
                    recordLocalVariable(vt, stPath);
                }
                case ThrowTree tt -> {
                    nonLogStatementCount++;
                    inspectThrow(tt, stPath);
                }
                case ReturnTree rt -> {
                    nonLogStatementCount++;
                    inspectReturn(rt, stPath);
                }
                case ExpressionStatementTree est -> inspectExpressionStatement(est, stPath);
                default -> {
                    nonLogStatementCount++;
                    inspectNestedStatement(stPath);
                }
            }
        }

        private void recordLocalVariable(VariableTree vt, TreePath vtPath) {
            var init = vt.getInitializer();
            var localName = vt.getName().toString();
            if (init == null || localName.isEmpty()) {
                return;
            }
            var el = trees.getElement(vtPath);
            if (referencesCaughtVar(new TreePath(vtPath, init))) {
                causeVars.add(el, localName);
            }
            if (CatchAstMatchers.isPureLocalInitializer(init)) {
                pureLocalVars.add(el, localName);
            }
        }

        private boolean referencesCaughtVar(TreePath rootPath) {
            return !unnamedVar && CatchAstMatchers.referencesIdent(rootPath, caughtVarSet::matchesIdent);
        }

        private void inspectThrow(ThrowTree tt, TreePath throwPath) {
            rethrows = true;
            var expr = tt.getExpression();
            if (!(expr instanceof NewClassTree nc) || erasedThrowPos != null) {
                return;
            }
            var thrownPath = new TreePath(throwPath, expr);
            var passesVar = argsPassExceptionOrCause(nc.getArguments(), thrownPath, causeVars);
            if (!passesVar && !nc.getArguments().isEmpty()
                    && (unnamedVar || !CatchAstMatchers.containsInitCause(blockPath, caughtVarSet::matchesIdent))) {
                var thrownTm = trees.getTypeMirror(thrownPath);
                if (symbols.hasThrowableCauseConstructor(thrownTm)) {
                    erasedThrowPos = locator.treePos(tt);
                    erasedThrownType = symbols.erasedTypeName(thrownTm);
                    erasedUsesMessage = !unnamedVar
                            && CatchAstMatchers.argsReferenceIdent(nc.getArguments(), thrownPath, caughtVarSet::matchesIdent);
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
            var expr = rt.getExpression();
            var exprPath = expr == null ? null : new TreePath(rtPath, expr);
            if (isFallbackReturn(exprPath)) {
                returnsFallback = true;
                fallbackText = expr == null ? "void" : expr.toString();
            }
        }

        private boolean isFallbackReturn(@Nullable TreePath exprPath) {
            if (exprPath == null) {
                return true;
            }
            var unwrapped = AstTrees.unwrapParensPath(exprPath);
            var cur = (ExpressionTree) unwrapped.getLeaf();
            if (CatchAstMatchers.isFallbackReturn(cur)) {
                return true;
            }
            if (cur instanceof MethodInvocationTree mi
                    && mi.getArguments().size() == 1
                    && isCompletedFutureOrStageCall(mi, unwrapped)) {
                return isFallbackReturn(new TreePath(unwrapped, mi.getArguments().get(0)));
            }
            return false;
        }

        private boolean isCompletedFutureOrStageCall(MethodInvocationTree mi, TreePath miPath) {
            if (trees.getElement(miPath) instanceof ExecutableElement ee) {
                var method = ee.getSimpleName().toString();
                return SymbolKeys.enclosingTypeFq(ee).equals("java.util.concurrent.CompletableFuture")
                        && (method.equals("completedFuture") || method.equals("completedStage"));
            }
            return CatchAstMatchers.isCompletedFutureOrStageCallAst(mi);
        }

        private void inspectExpressionStatement(ExpressionStatementTree est, TreePath estPath) {
            var expr = est.getExpression();
            if (CatchAstMatchers.isThreadInterruptCall(expr)) {
                restoresInterrupt = true;
            }
            var exprPath = new TreePath(estPath, expr);
            if (CatchAstMatchers.isConsolePrintCall(expr)) {
                printsToConsole = true;
            } else if (CatchAstMatchers.isStructuredLogCall(expr)) {
                hasLoggingCall = true;
                if (!causeVars.isEmpty() && CatchAstMatchers.passesExceptionObjectToCall(exprPath, causeVars::matchesIdent)) {
                    logsExceptionObject = true;
                }
            } else {
                nonLogStatementCount++;
                if (isObservableErrorHandlingExpr(expr, exprPath)) {
                    hasErrorHandlerCall = true;
                }
            }
        }

        private boolean isObservableErrorHandlingExpr(ExpressionTree expr, TreePath exprPath) {
            if (expr instanceof MethodInvocationTree mi) {
                return isObservableMethodCall(mi, exprPath);
            }
            return referencesCaughtVar(exprPath);
        }

        private boolean isObservableMethodCall(MethodInvocationTree mi, TreePath miPath) {
            var methodSelect = mi.getMethodSelect();
            var methodName = AstTrees.simpleCallName(mi);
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
                    && !hasObservableReceiver(new TreePath(new TreePath(miPath, ms), ms.getExpression()))) {
                return false;
            }
            if (!unnamedVar && !causeVars.isEmpty()
                    && CatchAstMatchers.argsReferenceIdent(mi.getArguments(), miPath, causeVars::matchesIdent)) {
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
                var recvName = AstTrees.simpleReceiverName(ms.getExpression());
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

        private boolean hasObservableReceiver(TreePath curPath) {
            ExpressionTree cur;
            while (true) {
                curPath = AstTrees.unwrapParensPath(curPath);
                cur = (ExpressionTree) curPath.getLeaf();
                if (cur instanceof MethodInvocationTree innerMi) {
                    var innerSel = innerMi.getMethodSelect();
                    if (innerSel instanceof IdentifierTree) {
                        return true;
                    }
                    if (innerSel instanceof MemberSelectTree innerMs) {
                        curPath = new TreePath(new TreePath(curPath, innerMs), innerMs.getExpression());
                    } else {
                        return false;
                    }
                } else if (cur instanceof MemberSelectTree innerMs) {
                    if (trees.getElement(curPath) instanceof TypeElement) {
                        return true;
                    }
                    curPath = new TreePath(curPath, innerMs.getExpression());
                } else {
                    break;
                }
            }
            if (cur instanceof IdentifierTree id) {
                var name = id.getName().toString();
                if (name.equals("this") || name.equals("super")) {
                    return true;
                }
                if (caughtVarSet.matchesIdent(curPath, id)) {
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
                        return !pureLocalVars.matchesIdent(curPath, id);
                    }
                    return true;
                }
                return !pureLocalVars.matchesIdent(curPath, id);
            }
            if (cur instanceof NewClassTree nc) {
                return !CatchAstMatchers.isPureLocalNewClass(nc);
            }
            return cur instanceof ArrayAccessTree;
        }

        private void inspectNestedStatement(TreePath stPath) {
            new TreePathScanner<Void, Void>() {
                private int nestedScopeDepth;

                @Override
                public Void visitCatch(CatchTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitCatch(node, null);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitLambdaExpression(node, null);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitClass(ClassTree node, Void p) {
                    nestedScopeDepth++;
                    try {
                        return super.visitClass(node, null);
                    } finally {
                        nestedScopeDepth--;
                    }
                }

                @Override
                public Void visitVariable(VariableTree vt, Void p) {
                    if (nestedScopeDepth == 0) {
                        recordLocalVariable(vt, getCurrentPath());
                    }
                    return super.visitVariable(vt, null);
                }

                @Override
                public Void visitReturn(ReturnTree node, Void p) {
                    if (nestedScopeDepth == 0) {
                        inspectReturn(node, getCurrentPath());
                    }
                    return super.visitReturn(node, null);
                }

                @Override
                public Void visitExpressionStatement(ExpressionStatementTree node, Void p) {
                    var expr = node.getExpression();
                    if (CatchAstMatchers.isConsolePrintCall(expr)) {
                        printsToConsole = true;
                        return null;
                    }
                    if (nestedScopeDepth == 0) {
                        var exprPath = new TreePath(getCurrentPath(), expr);
                        if (CatchAstMatchers.isStructuredLogCall(expr)) {
                            hasLoggingCall = true;
                            if (!causeVars.isEmpty()
                                    && CatchAstMatchers.passesExceptionObjectToCall(exprPath, causeVars::matchesIdent)) {
                                logsExceptionObject = true;
                            }
                            return null;
                        }
                        if (!hasErrorHandlerCall && isObservableErrorHandlingExpr(expr, exprPath)) {
                            hasErrorHandlerCall = true;
                        }
                    }
                    return super.visitExpressionStatement(node, null);
                }

                @Override
                public Void visitThrow(ThrowTree node, Void p) {
                    if (nestedScopeDepth == 0) {
                        inspectThrow(node, getCurrentPath());
                    } else {
                        rethrows = true;
                    }
                    return super.visitThrow(node, null);
                }

                @Override
                public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    if (!restoresInterrupt && CatchAstMatchers.isThreadInterruptCall(node)) {
                        restoresInterrupt = true;
                    }
                    return super.visitMethodInvocation(node, null);
                }
            }.scan(stPath, null);
        }

        CatchFact toFact(CatchTree node, @Nullable String fromDeclKey, CaughtTypes caught) {
            if (caught.isInterrupted() && !rethrows && !restoresInterrupt
                    && CatchAstMatchers.restoresInterruptInEnclosingMethod(catchPath, block)) {
                restoresInterrupt = true;
            }
            var onlyLogs = statementCount > 0 && nonLogStatementCount == 0 && !rethrows;
            var effectiveFallback = !rethrows && returnsFallback;
            var caughtTypes = caught.names();
            var inParseProbe = CatchAstMatchers.isParseProbeContext(catchPath, caughtTypes, effectiveFallback)
                    || CatchAstMatchers.isCloneMethodCatch(catchPath, caughtTypes)
                    || (onlyLogs && !printsToConsole && !caughtTypes.isEmpty()
                    && caughtTypes.stream().allMatch(CatchAstMatchers.BENIGN_PROBE_EXCEPTIONS::contains));
            var inCleanupOrBoundary = onlyLogs
                    && (printsToConsole || !logsExceptionObject)
                    && isCleanupOrBoundaryContext(catchPath);

            return new CatchFact(
                    fromDeclKey, locator.treePos(node), caughtTypes, varName,
                    isEmpty, emptyHasIntentComment, onlyLogs, hasLoggingCall, logsExceptionObject, printsToConsole,
                    effectiveFallback, fallbackText, restoresInterrupt,
                    rethrows, caught.isInterrupted(), erasedThrowPos, erasedThrownType, reWrapsUnchecked,
                    inParseProbe, hasErrorHandlerCall, erasedUsesMessage, inCleanupOrBoundary
            );
        }

        private static boolean hasNonTodoComment(BlockTree block, SourceLocator locator) {
            var blockSlice = locator.slice(locator.treePos(block));
            return (blockSlice.contains("//") || blockSlice.contains("/*"))
                    && !JavaLex.containsTodoMarker(blockSlice);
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
            VarSet causeVars
    ) {
        if (causeVars.isEmpty()) {
            return false;
        }
        for (var arg : args) {
            var argPath = new TreePath(newClassPath, arg);
            if (CatchAstMatchers.isExceptionRef(argPath, causeVars::matchesIdent)) {
                return true;
            }
            if (CatchAstMatchers.referencesIdent(argPath, causeVars::matchesIdent)) {
                var argTm = trees.getTypeMirror(argPath);
                if (symbols.isSubtypeOf(argTm, "java.lang.Throwable")) {
                    return true;
                }
            }
        }
        return false;
    }
}
