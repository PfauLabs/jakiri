package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ArrayAccessTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.UnionType;
import javax.lang.model.type.WildcardType;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Analyzes [CatchTree] blocks for `silent-exception` and `exception-cause-erasure`.
@RequiredArgsConstructor
final class CatchAnalyzer {
    /// What a method of an exception calls to get its own text.
    private static final Set<String> OWN_MESSAGE =
            Set.of("getMessage", "getLocalizedMessage", "getCause", "getStackTrace", "toString");

    /// Looks for `this` and for the message of an exception in its own code.
    private static final class OwnMessageScanner extends AstTrees.PredicateScanner {
        @Override
        public Void visitIdentifier(IdentifierTree name, Void p) {
            var isOwn = name.getName().contentEquals("this")
                    || OWN_MESSAGE.contains(name.getName().toString());
            return isOwn ? markFound() : super.visitIdentifier(name, p);
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree select, Void p) {
            if (OWN_MESSAGE.contains(select.getIdentifier().toString())) {
                return markFound();
            }
            // `this.element` alone is no message.
            return select.getExpression() instanceof IdentifierTree ? null : super.visitMemberSelect(select, p);
        }
    }

    private record CaughtTypes(List<String> names, boolean isInterrupted, boolean allUnchecked) {}

    private final Trees trees;
    private final SymbolKeys symbols;

    @Nullable CatchFact analyze(CatchTree node, TreePath catchPath, @Nullable String fromDeclKey, SourceLocator locator) {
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
        var state = new CatchBlockState(varName, unnamedVar, catchEl, block, catchPath, caught.allUnchecked(), locator);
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

    /// Tracks variables by resolved [Element] identity so shadowed nested locals do not collide,
    /// falling back to identifier name only when `trees.getElement` returns `null`.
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
            var el = trees.getElement(identPath);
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
                SourceLocator locator) {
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
            var initPath = new TreePath(vtPath, init);
            if (referencesCaughtVar(initPath)) {
                causeVars.add(el, localName);
            }
            if (CatchAstMatchers.isPureLocalInitializer(init)) {
                pureLocalVars.add(el, localName);
            }
            if (!hasErrorHandlerCall && isObservableCallExpr(initPath)) {
                hasErrorHandlerCall = true;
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
            if (!passesVar
                    && !nc.getArguments().isEmpty()
                    && (unnamedVar || !CatchAstMatchers.containsInitCause(blockPath, caughtVarSet::matchesIdent))) {
                var thrownTm = trees.getTypeMirror(thrownPath);
                if (symbols.hasThrowableCauseConstructor(thrownTm)) {
                    erasedThrowPos = locator.treePos(tt);
                    erasedThrownType = symbols.erasedTypeName(thrownTm);
                    erasedUsesMessage = !unnamedVar
                            && CatchAstMatchers.argsReferenceIdent(
                                    nc.getArguments(), thrownPath, caughtVarSet::matchesIdent);
                }
            } else if (passesVar
                    && allUnchecked
                    && nc.getArguments().size() == 1
                    && nc.getArguments().get(0) instanceof IdentifierTree) {
                var thrownTm = trees.getTypeMirror(thrownPath);
                if (symbols.erasedTypeName(thrownTm).equals("java.lang.RuntimeException")) {
                    reWrapsUnchecked = true;
                    erasedThrowPos = locator.treePos(tt);
                    erasedThrownType = "java.lang.RuntimeException";
                }
            }
        }

        private void inspectReturn(ReturnTree rt, TreePath rtPath) {
            var expr = rt.getExpression();
            if (expr == null) {
                returnsFallback = true;
                fallbackText = "void";
                return;
            }
            var exprPath = new TreePath(rtPath, expr);
            if (isFallbackReturn(exprPath)) {
                returnsFallback = true;
                fallbackText = expr.toString();
            } else if (!hasErrorHandlerCall && isObservableCallExpr(exprPath)) {
                hasErrorHandlerCall = true;
            }
        }

        private boolean isObservableCallExpr(TreePath exprPath) {
            var unwrapped = AstTrees.unwrapParensAndCastsPath(exprPath);
            return unwrapped.getLeaf() instanceof MethodInvocationTree mi && isObservableMethodCall(mi, unwrapped);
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
                return isFallbackReturn(
                        new TreePath(unwrapped, mi.getArguments().get(0)));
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
                if (!causeVars.isEmpty()
                        && CatchAstMatchers.passesExceptionObjectToCall(exprPath, causeVars::matchesIdent)) {
                    logsExceptionObject = true;
                }
            } else {
                nonLogStatementCount++;
                if (expr instanceof MethodInvocationTree mi && isSneakyThrowCall(mi, exprPath)) {
                    rethrows = true;
                }
                if (isObservableErrorHandlingExpr(expr, exprPath)) {
                    hasErrorHandlerCall = true;
                }
            }
        }

        private boolean isSneakyThrowCall(MethodInvocationTree mi, TreePath miPath) {
            if (causeVars.isEmpty() || mi.getArguments().isEmpty()) {
                return false;
            }
            if (!(trees.getElement(miPath) instanceof ExecutableElement ee)) {
                return false;
            }
            if (!isSneakyThrowSignature(ee)) {
                return false;
            }
            return argsPassExceptionOrCause(mi.getArguments(), miPath, causeVars);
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
            if (isReportOfItself(methodSelect, new TreePath(miPath, methodSelect), miPath)) {
                return true;
            }
            if (methodSelect instanceof MemberSelectTree ms
                    && !hasObservableReceiver(new TreePath(new TreePath(miPath, ms), ms.getExpression()))) {
                return false;
            }
            if (!unnamedVar
                    && !causeVars.isEmpty()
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
            if (owner != null
                    && CatchAstMatchers.isErrorReportingCollaborator(
                            owner.getSimpleName().toString())) {
                return true;
            }
            if (methodSelect instanceof MemberSelectTree ms) {
                var recvName = AstTrees.simpleReceiverName(ms.getExpression());
                if (recvName != null && CatchAstMatchers.isErrorReportingCollaborator(recvName)) {
                    return true;
                }
            }
            return hasErrorReportingArg(mi.getArguments(), miPath);
        }

        /// `e.printError(environment)`: a method of the exception itself that hands its message on.
        private boolean isReportOfItself(ExpressionTree methodSelect, TreePath selectPath, TreePath miPath) {
            if (!(methodSelect instanceof MemberSelectTree select)
                    || !(AstTrees.unwrapParensPath(new TreePath(selectPath, select.getExpression()))
                                    .getLeaf()
                            instanceof IdentifierTree receiver)
                    || !caughtVarSet.matchesIdent(new TreePath(selectPath, receiver), receiver)
                    || !(trees.getElement(miPath) instanceof ExecutableElement method)
                    || !Set.of(TypeKind.VOID, TypeKind.BOOLEAN)
                            .contains(method.getReturnType().getKind())
                    || SymbolKeys.enclosingTypeFq(method).startsWith("java.")) {
                return false;
            }
            var source = trees.getTree(method);
            // Without a source, another module has compiled it.
            return (source != null && source.getBody() != null)
                    ? handsItselfOn(source)
                    : CatchAstMatchers.isErrorReportingMethodName(
                            method.getSimpleName().toString());
        }

        /// Whether a method of an exception passes the exception or its message to another call.
        private static boolean handsItselfOn(MethodTree method) {
            return new AstTrees.PredicateScanner() {
                @Override
                public Void visitMethodInvocation(MethodInvocationTree call, Void p) {
                    return new OwnMessageScanner().matchesAny(call.getArguments())
                            ? markFound()
                            : super.visitMethodInvocation(call, p);
                }
            }.matches(method.getBody());
        }

        private boolean hasErrorReportingArg(List<? extends ExpressionTree> args, TreePath miPath) {
            for (var arg : args) {
                var argPath = AstTrees.unwrapParensPath(new TreePath(miPath, arg));
                var cur = (ExpressionTree) argPath.getLeaf();
                var argName = AstTrees.simpleReceiverName(cur);
                if (argName != null && CatchAstMatchers.isErrorReportingCollaborator(argName)) {
                    return true;
                }
                var typeFq = symbols.erasedTypeName(trees.getTypeMirror(argPath));
                if (!typeFq.isEmpty() && CatchAstMatchers.isErrorReportingCollaborator(SymbolKeys.simpleName(typeFq))) {
                    return true;
                }
                if (cur instanceof MethodInvocationTree argMi
                        && CatchAstMatchers.isErrorReportingMethodName(AstTrees.simpleCallName(argMi))) {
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
            return symbols.isSubtypeOf(type, "java.util.Collection") || symbols.isSubtypeOf(type, "java.util.Map");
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
            AstTrees.scan(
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
                                recordLocalVariable(vt, getCurrentPath());
                            }
                            return super.visitVariable(vt, p);
                        }

                        @Override
                        public Void visitReturn(ReturnTree node, Void p) {
                            if (nestedScopeDepth == 0) {
                                inspectReturn(node, getCurrentPath());
                            }
                            return super.visitReturn(node, p);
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
                                            && CatchAstMatchers.passesExceptionObjectToCall(
                                                    exprPath, causeVars::matchesIdent)) {
                                        logsExceptionObject = true;
                                    }
                                    return null;
                                }
                                if (!rethrows
                                        && expr instanceof MethodInvocationTree mi
                                        && isSneakyThrowCall(mi, exprPath)) {
                                    rethrows = true;
                                }
                                if (!hasErrorHandlerCall && isObservableErrorHandlingExpr(expr, exprPath)) {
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
                    },
                    stPath);
        }

        CatchFact toFact(CatchTree node, @Nullable String fromDeclKey, CaughtTypes caught) {
            if (caught.isInterrupted()
                    && !rethrows
                    && !restoresInterrupt
                    && CatchAstMatchers.restoresInterruptInEnclosingMethod(catchPath, block)) {
                restoresInterrupt = true;
            }
            var onlyLogs = statementCount > 0 && nonLogStatementCount == 0 && !rethrows;
            var effectiveFallback = !rethrows && returnsFallback;
            var caughtTypes = caught.names();
            var inParseProbe = CatchContextClassifier.isParseProbeContext(catchPath, caughtTypes, effectiveFallback)
                    || CatchContextClassifier.isCloneMethodCatch(catchPath, caughtTypes)
                    || (isEmpty
                            && !caught.isInterrupted()
                            && CatchContextClassifier.isInvertedParseProbeCatch(catchPath, caughtTypes))
                    || (onlyLogs
                            && !printsToConsole
                            && !caughtTypes.isEmpty()
                            && CatchContextClassifier.BENIGN_PROBE_EXCEPTIONS.containsAll(caughtTypes));
            var inCleanupOrBoundary = ((onlyLogs && (printsToConsole || !logsExceptionObject)) || effectiveFallback)
                    && CatchContextClassifier.isCleanupOrBoundaryContext(catchPath, trees, symbols);
            var inPureCleanup = isEmpty && CatchContextClassifier.isPureCleanupContext(catchPath);

            return CatchFact.builder()
                    .fromDeclKey(fromDeclKey)
                    .pos(locator.treePos(node))
                    .caughtTypes(caughtTypes)
                    .varName(varName)
                    .isEmpty(isEmpty)
                    .emptyHasIntentComment(emptyHasIntentComment)
                    .onlyLogs(onlyLogs)
                    .hasLoggingCall(hasLoggingCall)
                    .logsExceptionObject(logsExceptionObject)
                    .printsToConsole(printsToConsole)
                    .returnsFallback(effectiveFallback)
                    .fallbackText(fallbackText)
                    .restoresInterrupt(restoresInterrupt)
                    .rethrows(rethrows)
                    .isInterruptedException(caught.isInterrupted())
                    .erasedThrowPos(erasedThrowPos)
                    .erasedThrownType(erasedThrownType)
                    .reWrapsUnchecked(reWrapsUnchecked)
                    .inParseProbeHelper(inParseProbe)
                    .hasErrorHandlerCall(hasErrorHandlerCall)
                    .erasedUsesMessage(erasedUsesMessage)
                    .inCleanupOrBoundary(inCleanupOrBoundary)
                    .inPureCleanup(inPureCleanup)
                    .build();
        }

        private static boolean hasNonTodoComment(BlockTree block, SourceLocator locator) {
            var blockPos = locator.treePos(block);
            var blockSlice = locator.slice(blockPos);
            if ((blockSlice.contains("//") || blockSlice.contains("/*")) && !JavaLex.containsTodoMarker(blockSlice)) {
                return true;
            }
            var tail = locator.restOfLineAfter(blockPos.endOffset()).stripLeading();
            return (tail.startsWith("//") || tail.startsWith("/*")) && !JavaLex.containsTodoMarker(tail);
        }
    }

    private boolean isSneakyThrowSignature(ExecutableElement ee) {
        var typeParams = ee.getTypeParameters();
        var thrownTypes = ee.getThrownTypes();
        if (typeParams.isEmpty() || thrownTypes.isEmpty()) {
            return false;
        }
        var hasThrowableParam = false;
        for (var param : ee.getParameters()) {
            if (symbols.isSubtypeOf(param.asType(), "java.lang.Throwable")) {
                hasThrowableParam = true;
                break;
            }
        }
        if (!hasThrowableParam) {
            return false;
        }
        for (var tpe : typeParams) {
            if (!hasThrowableUpperBound(tpe) || !isThrownTypeParam(tpe, thrownTypes)) {
                continue;
            }
            var appearsInParams = false;
            for (var param : ee.getParameters()) {
                if (containsTypeParameter(param.asType(), tpe, new HashSet<>())) {
                    appearsInParams = true;
                    break;
                }
            }
            if (!appearsInParams) {
                return true;
            }
        }
        return false;
    }

    private boolean hasThrowableUpperBound(TypeParameterElement tpe) {
        for (var bound : tpe.getBounds()) {
            if (symbols.isSubtypeOf(bound, "java.lang.Throwable")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isThrownTypeParam(TypeParameterElement tpe, List<? extends TypeMirror> thrownTypes) {
        for (var thrown : thrownTypes) {
            if (thrown instanceof TypeVariable tv && tv.asElement().equals(tpe)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTypeParameter(
            @Nullable TypeMirror tm, TypeParameterElement target, Set<TypeMirror> visited) {
        if (tm == null || !visited.add(tm)) {
            return false;
        }
        return switch (tm) {
            case TypeVariable tv ->
                tv.asElement().equals(target)
                        || containsTypeParameter(tv.getUpperBound(), target, visited)
                        || containsTypeParameter(tv.getLowerBound(), target, visited);
            case DeclaredType dt -> {
                for (var arg : dt.getTypeArguments()) {
                    if (containsTypeParameter(arg, target, visited)) {
                        yield true;
                    }
                }
                var enc = dt.getEnclosingType();
                yield enc.getKind() != TypeKind.NONE && containsTypeParameter(enc, target, visited);
            }
            case WildcardType wt ->
                containsTypeParameter(wt.getExtendsBound(), target, visited)
                        || containsTypeParameter(wt.getSuperBound(), target, visited);
            case ArrayType at -> containsTypeParameter(at.getComponentType(), target, visited);
            case IntersectionType it -> {
                for (var bound : it.getBounds()) {
                    if (containsTypeParameter(bound, target, visited)) {
                        yield true;
                    }
                }
                yield false;
            }
            case UnionType ut -> {
                for (var alt : ut.getAlternatives()) {
                    if (containsTypeParameter(alt, target, visited)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private boolean argsPassExceptionOrCause(
            List<? extends ExpressionTree> args, TreePath newClassPath, VarSet causeVars) {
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
