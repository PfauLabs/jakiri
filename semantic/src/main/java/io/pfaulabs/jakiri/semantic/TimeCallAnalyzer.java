package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssertTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.jakiri.semantic.AsyncBlockingAnalyzer.CallMatcher;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallKind;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Classifies wall-clock and sleep calls for {@code time-in-test}, driven declaratively
 * by {@link SemanticModels}.
 */
final class TimeCallAnalyzer {
    private static final List<String> ASSERT_PREFIXES = List.of("assert", "expect", "should", "verify");
    private static final Set<String> NULLNESS_ASSERT_EXACT = Set.of("assertnotnull", "assertnull");
    private static final Set<String> ASSERT_MATCHER_EXACT = Set.of(
            "isbefore",
            "isafter",
            "isbetween",
            "isequalto",
            "isnotequalto",
            "iscloseto",
            "isbeforeorequalto",
            "isafterorequalto");
    private static final List<String> ASSERT_MATCHER_PREFIXES = List.of("islessthan", "isgreaterthan");
    private static final Set<String> ZERO_ARG_TIME_CONVERSIONS =
            Set.of("toepochmilli", "getepochsecond", "gettime", "gettimeinmillis", "millis", "instant", "toinstant");
    private static final Set<String> TIME_OR_MATCHER_EXACT =
            Set.of("compareto", "between", "truncatedto", "atzone", "atoffset", "equalto", "within");
    private static final List<String> TIME_OR_MATCHER_PREFIXES = List.of("plus", "minus", "lessthan", "greaterthan");

    private final CallMatcher sleepMatcher;
    private final Set<String> wallClockZeroArgTypes;
    private final CallMatcher wallClockCallMatcher;

    TimeCallAnalyzer(SemanticModels models) {
        this.sleepMatcher = CallMatcher.compile(models.sleepCalls());
        var zeroArgTypes = new HashSet<String>();
        var clockCalls = new ArrayList<String>();
        for (var entry : models.wallClocks()) {
            if (entry.indexOf('#') >= 0) {
                clockCalls.add(entry);
            } else {
                zeroArgTypes.add(entry);
            }
        }
        this.wallClockZeroArgTypes = Set.copyOf(zeroArgTypes);
        this.wallClockCallMatcher = CallMatcher.compile(clockCalls);
    }

    @Nullable TimeCallFact detectTimeCall(
            @Nullable String fromDeclKey,
            String ownerFq,
            String methodName,
            MethodInvocationTree node,
            TreePath callPath,
            Pos pos) {
        var argCount = node.getArguments().size();
        TimeCallKind kind = null;
        if (sleepMatcher.matchesDirect(ownerFq, methodName)) {
            if (methodName.equals("sleep") && isZeroDurationArg(node.getArguments())) {
                return null;
            }
            kind = TimeCallKind.SLEEP;
        } else if ((wallClockZeroArgTypes.contains(ownerFq) && methodName.equals("now") && argCount == 0)
                || wallClockCallMatcher.matchesDirect(ownerFq, methodName)) {
            kind = TimeCallKind.WALL_CLOCK;
        }
        if (kind == null) return null;
        if (kind == TimeCallKind.WALL_CLOCK) {
            if (!isInsideAssertion(callPath)) return null;
            if (ownerFq.equals("java.lang.System")
                    && (methodName.equals("nanoTime") || methodName.equals("currentTimeMillis"))
                    && isInsidePollingLoop(callPath)) {
                return null;
            }
        } else if (isInsidePollingLoop(callPath)
                || isInsideWorkerTask(callPath)
                || isInTimeoutOrNoAssertTest(callPath)) {
            return null;
        }
        return new TimeCallFact(fromDeclKey, pos, ownerFq + "." + methodName, kind);
    }

    @Nullable TimeCallFact detectTimeConstructor(
            @Nullable String fromDeclKey, String ownerFq, NewClassTree node, TreePath callPath, Pos pos) {
        if (node.getArguments().isEmpty()
                && wallClockCallMatcher.matchesDirect(ownerFq, "<init>")
                && isInsideAssertion(callPath)) {
            return new TimeCallFact(fromDeclKey, pos, ownerFq + ".<init>", TimeCallKind.WALL_CLOCK);
        }
        return null;
    }

    private static boolean isZeroDurationArg(List<? extends ExpressionTree> args) {
        if (args.size() == 1) {
            var arg = AstTrees.unwrapParens(args.get(0));
            if (isZeroLiteral(arg)) {
                return true;
            }
            return Objects.equals(AstTrees.simpleReceiverName(arg), "ZERO");
        }
        if (args.size() == 2) {
            return isZeroLiteral(AstTrees.unwrapParens(args.get(0)))
                    && isZeroLiteral(AstTrees.unwrapParens(args.get(1)));
        }
        return false;
    }

    private static boolean isZeroLiteral(ExpressionTree expr) {
        return expr instanceof LiteralTree lt && lt.getValue() instanceof Number n && n.longValue() == 0L;
    }

    private static boolean isInsideAssertion(TreePath callPath) {
        for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof AssertTree) {
                return true;
            }
            if (leaf instanceof MethodInvocationTree mi) {
                var name = AstTrees.simpleCallName(mi).toLowerCase(Locale.ROOT);
                if (NULLNESS_ASSERT_EXACT.contains(name)) {
                    return false;
                }
                if (isAssertCallName(name)) {
                    return true;
                }
                if (isAssertMatcherCallName(name) && receiverStartsWithAssert(mi)) {
                    return true;
                }
                if (isTimeOrMatcherCall(name, mi)) {
                    continue;
                }
                return false;
            }
            if (leaf instanceof StatementTree || leaf instanceof MethodTree || leaf instanceof LambdaExpressionTree) {
                break;
            }
        }
        return false;
    }

    private static boolean isAssertCallName(String lower) {
        return lower.equals("fail") || startsWithAny(lower, ASSERT_PREFIXES);
    }

    private static boolean isAssertMatcherCallName(String lower) {
        return ASSERT_MATCHER_EXACT.contains(lower) || startsWithAny(lower, ASSERT_MATCHER_PREFIXES);
    }

    private static boolean isTimeOrMatcherCall(String lower, MethodInvocationTree mi) {
        if (isAssertMatcherCallName(lower)
                || TIME_OR_MATCHER_EXACT.contains(lower)
                || startsWithAny(lower, TIME_OR_MATCHER_PREFIXES)) {
            return true;
        }
        return mi.getArguments().isEmpty()
                && (ZERO_ARG_TIME_CONVERSIONS.contains(lower) || lower.startsWith("tolocaldate"));
    }

    private static boolean startsWithAny(String value, List<String> prefixes) {
        for (var prefix : prefixes) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean receiverStartsWithAssert(MethodInvocationTree mi) {
        ExpressionTree cur = mi;
        while (cur instanceof MethodInvocationTree call) {
            if (isAssertCallName(AstTrees.simpleCallName(call).toLowerCase(Locale.ROOT))) {
                return true;
            }
            if (call.getMethodSelect() instanceof MemberSelectTree ms) {
                cur = ms.getExpression();
            } else {
                break;
            }
        }
        return false;
    }

    private static boolean isInTimeoutOrNoAssertTest(TreePath callPath) {
        var enclosing = AstTrees.enclosingMethod(callPath);
        if (enclosing == null || enclosing.getModifiers() == null) {
            return false;
        }
        var isAnnotatedTest = false;
        for (var a : enclosing.getModifiers().getAnnotations()) {
            var sn = SymbolKeys.simpleTreeName(a.getAnnotationType());
            if (sn.equals("Timeout")) {
                return true;
            }
            if (MethodBodyAnalyzer.TEST_METHOD_SIMPLE_NAMES.contains(sn)) {
                isAnnotatedTest = true;
                if (hasTimeoutAttribute(a)) {
                    return true;
                }
            }
        }
        return isAnnotatedTest && enclosing.getBody() != null && !containsAssertion(enclosing.getBody());
    }

    private static boolean hasTimeoutAttribute(AnnotationTree a) {
        for (var arg : a.getArguments()) {
            if (arg instanceof AssignmentTree assign
                    && assign.getVariable().toString().toLowerCase(Locale.ROOT).contains("timeout")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAssertion(BlockTree body) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitAssert(AssertTree node, Void p) {
                return markFound();
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var name = AstTrees.simpleCallName(node).toLowerCase(Locale.ROOT);
                if (isAssertCallName(name) || name.startsWith("check")) {
                    return markFound();
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(body);
    }

    private static boolean isInsidePollingLoop(TreePath callPath) {
        for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof WhileLoopTree || leaf instanceof DoWhileLoopTree) {
                return true;
            }
            if (leaf instanceof ForLoopTree fl && (containsEarlyExit(fl.getStatement()) || hasCompoundCondition(fl))) {
                return true;
            }
            if (leaf instanceof MethodTree) {
                break;
            }
        }
        return false;
    }

    private static boolean hasCompoundCondition(ForLoopTree fl) {
        var cond = fl.getCondition();
        if (cond == null) {
            return false;
        }
        return AstTrees.unwrapParens(cond) instanceof BinaryTree bt
                && (bt.getKind() == Tree.Kind.CONDITIONAL_AND || bt.getKind() == Tree.Kind.CONDITIONAL_OR);
    }

    private static boolean isInsideWorkerTask(TreePath callPath) {
        for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof LambdaExpressionTree) {
                var parent = p.getParentPath() != null ? p.getParentPath().getLeaf() : null;
                if (parent instanceof MethodInvocationTree mi) {
                    var m = AstTrees.simpleCallName(mi).toLowerCase(Locale.ROOT);
                    if (m.startsWith("asserttimeout")) {
                        return true;
                    }
                    if (m.startsWith("assert")) {
                        continue;
                    }
                }
                return true;
            } else if (leaf instanceof ClassTree ct && ct.getSimpleName().isEmpty()) {
                return true;
            } else if (leaf instanceof MethodTree) {
                var parentPath = p.getParentPath();
                if (parentPath != null
                        && parentPath.getLeaf() instanceof ClassTree ct
                        && ct.getSimpleName().isEmpty()) {
                    return true;
                }
                break;
            }
        }
        return false;
    }

    private static boolean containsEarlyExit(StatementTree st) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitBreak(BreakTree node, Void p) {
                return markFound();
            }

            @Override
            public Void visitReturn(ReturnTree node, Void p) {
                return markFound();
            }
        }.matches(st);
    }
}
