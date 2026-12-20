package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ExecutableElement;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Extracts {@link ThrowFact}s and {@link MessageMatchFact}s from {@code throw} statements and
 * {@code try}/{@code catch} blocks for the {@code stringly-matched-exception} rule.
 */
@RequiredArgsConstructor
final class ExceptionMessageMatchAnalyzer {
    private static final Set<String> MESSAGE_MATCH_METHODS = Set.of(
            "contains", "startsWith", "endsWith", "equals", "equalsIgnoreCase", "matches", "indexOf", "lastIndexOf");

    private record PendingMessageMatch(Pos matchPos, String method, String needle, boolean caseInsensitive) {}

    private record TryBodyInfo(List<String> directCallees, List<ThrowFact> directThrows) {}

    private final Trees trees;
    private final SymbolKeys symbols;

    static @Nullable ThrowFact extractThrowFact(ThrowTree node, @Nullable String fromDeclKey, SourceLocator locator) {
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
            TryTree tryNode, TreePath tryPath, @Nullable String fromDeclKey, SourceLocator locator) {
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
            AstTrees.scan(
                    new CatchMessageMatchScanner(catchVar, locator, pending),
                    new TreePath(new TreePath(tryPath, ct), block));
        }
        if (pending.isEmpty()) {
            return List.of();
        }

        var tryInfo = scanTryBody(tryNode, tryPath, fromDeclKey, locator);
        var results = new ArrayList<MessageMatchFact>(pending.size());
        for (var pm : pending) {
            results.add(new MessageMatchFact(
                    fromDeclKey,
                    pm.matchPos(),
                    pm.method(),
                    pm.needle(),
                    pm.caseInsensitive(),
                    tryInfo.directCallees(),
                    tryInfo.directThrows()));
        }
        return List.copyOf(results);
    }

    private TryBodyInfo scanTryBody(
            TryTree tryNode, TreePath tryPath, @Nullable String fromDeclKey, SourceLocator locator) {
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
            AstTrees.scan(tryScanner, new TreePath(tryPath, res));
        }
        if (tryNode.getBlock() != null) {
            AstTrees.scan(tryScanner, new TreePath(tryPath, tryNode.getBlock()));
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
                    caseInsensitive =
                            method.equals("equalsIgnoreCase") || CatchAstMatchers.isCaseFolded(msgExpr, caseFoldedVars);
                }
            } else if (method.equals("equals")
                    && args.size() == 2
                    && CatchAstMatchers.receiverEndsWith(recv, "Objects")) {
                if ((needle = stringLiteralIfMsg(args.get(0), args.get(1))) != null) {
                    msgExpr = args.get(0);
                } else if ((needle = stringLiteralIfMsg(args.get(1), args.get(0))) != null) {
                    msgExpr = args.get(1);
                }
                if (msgExpr != null) {
                    caseInsensitive = CatchAstMatchers.isCaseFolded(msgExpr, caseFoldedVars);
                }
            } else if (method.equals("matches")
                    && args.size() == 2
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
                    ? s
                    : null;
        }
    }
}
