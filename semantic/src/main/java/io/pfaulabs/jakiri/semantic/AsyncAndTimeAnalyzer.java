package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import io.pfaulabs.jakiri.semantic.Facts.AsyncContext;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallKind;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;

/**
 * Classifies async contexts, blocking calls (with Java 21+ Virtual Threads and reactive scheduler
 * awareness), and wall-clock / sleep calls for {@code blocking-in-async} and {@code time-in-test},
 * driven declaratively by {@link SemanticModels}.
 */
final class AsyncAndTimeAnalyzer {
    private static final Set<String> DOWNSTREAM_SCHEDULER_METHODS = Set.of(
            "publishOn", "observeOn", "emitOn"
    );

    private final SymbolKeys symbols;
    private final CallMatcher blockingMatcher;
    private final CallMatcher nonBlockingMatcher;
    private final CallMatcher sleepMatcher;
    private final Set<String> wallClockZeroArgTypes;
    private final CallMatcher wallClockCallMatcher;
    private final SemanticModels.FqMatcher reactiveTypeMatcher;
    private final SemanticModels.FqMatcher asyncCallbackMatcher;
    private final SemanticModels.FqMatcher asyncHandlerMatcher;
    private final Set<String> blockingOffloadMethods;
    private final Set<String> blockingSchedulerMethods;
    private final List<SchedulerToken> blockingSchedulerTokens;

    AsyncAndTimeAnalyzer(SymbolKeys symbols, SemanticModels models) {
        this.symbols = symbols;
        var m = models != null ? models : SemanticModels.EMPTY;
        this.blockingMatcher = CallMatcher.compile(m.blockingCalls());
        this.nonBlockingMatcher = CallMatcher.compile(m.nonBlockingCalls());
        this.sleepMatcher = CallMatcher.compile(m.sleepCalls());
        var zeroArgTypes = new HashSet<String>();
        var clockCalls = new ArrayList<String>();
        for (var entry : m.wallClocks()) {
            if (entry.indexOf('#') >= 0) {
                clockCalls.add(entry);
            } else {
                zeroArgTypes.add(entry);
            }
        }
        this.wallClockZeroArgTypes = Set.copyOf(zeroArgTypes);
        this.wallClockCallMatcher = CallMatcher.compile(clockCalls);
        this.reactiveTypeMatcher = SemanticModels.FqMatcher.compile(m.reactiveTypes());
        this.asyncCallbackMatcher = SemanticModels.FqMatcher.compile(m.asyncCallbackOwners());
        this.asyncHandlerMatcher = SemanticModels.FqMatcher.compile(m.asyncHandlerSupertypes());
        this.blockingOffloadMethods = m.blockingOffloadMethods();
        this.blockingSchedulerMethods = m.blockingSchedulerMethods();
        this.blockingSchedulerTokens = m.blockingSchedulerTokens().stream()
                .map(SchedulerToken::parse)
                .toList();
    }

    private record SchedulerToken(String receiverSimpleName, String memberOrToken) {
        static SchedulerToken parse(String raw) {
            var dot = raw.indexOf('.');
            if (dot > 0 && dot < raw.length() - 1) {
                return new SchedulerToken(raw.substring(0, dot), raw.substring(dot + 1));
            }
            return new SchedulerToken(null, raw);
        }
    }

    private record MethodRule(Set<String> exactMethods, List<String> methodPrefixes, boolean allMethods) {
        boolean matchesMethod(String methodName) {
            if (allMethods || exactMethods.contains(methodName)) {
                return true;
            }
            for (var prefix : methodPrefixes) {
                if (methodName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    private record SubtypeRule(String superOwner, MethodRule rule) {}

    private record CallMatcher(
            Map<String, MethodRule> byOwner,
            Map<String, List<String>> subtypeOwnersByExactMethod,
            List<SubtypeRule> wildcardSubtypeRules
    ) {
        static CallMatcher compile(Iterable<String> specs) {
            var exactByOwner = new HashMap<String, Set<String>>();
            var prefixByOwner = new HashMap<String, Set<String>>();
            var allByOwner = new HashSet<String>();
            var allOwners = new TreeSet<String>();

            for (var raw : specs) {
                var hash = raw.indexOf('#');
                if (hash <= 0 || hash >= raw.length() - 1) {
                    continue;
                }
                var owner = raw.substring(0, hash);
                var method = raw.substring(hash + 1);
                allOwners.add(owner);
                if (method.equals("*")) {
                    allByOwner.add(owner);
                } else if (method.endsWith("*")) {
                    prefixByOwner.computeIfAbsent(owner, k -> new TreeSet<>())
                            .add(method.substring(0, method.length() - 1));
                } else {
                    exactByOwner.computeIfAbsent(owner, k -> new TreeSet<>()).add(method);
                }
            }

            var byOwner = new HashMap<String, MethodRule>();
            var exactSubtypes = new HashMap<String, List<String>>();
            var wildcardSubtypeRules = new ArrayList<SubtypeRule>();
            for (var owner : allOwners) {
                var exactSet = exactByOwner.getOrDefault(owner, Set.of());
                var prefixes = List.copyOf(prefixByOwner.getOrDefault(owner, Set.of()));
                var all = allByOwner.contains(owner);
                var rule = new MethodRule(Set.copyOf(exactSet), prefixes, all);
                byOwner.put(owner, rule);
                for (var method : exactSet) {
                    exactSubtypes.computeIfAbsent(method, k -> new ArrayList<>()).add(owner);
                }
                if (all || !prefixes.isEmpty()) {
                    wildcardSubtypeRules.add(new SubtypeRule(owner, rule));
                }
            }
            var frozenExactSubtypes = new HashMap<String, List<String>>(exactSubtypes.size());
            for (var e : exactSubtypes.entrySet()) {
                frozenExactSubtypes.put(e.getKey(), List.copyOf(e.getValue()));
            }
            return new CallMatcher(byOwner, frozenExactSubtypes, List.copyOf(wildcardSubtypeRules));
        }

        boolean matchesDirect(String ownerFq, String methodName) {
            var rule = byOwner.get(ownerFq);
            return rule != null && rule.matchesMethod(methodName);
        }

        boolean matchesWithSubtypes(String ownerFq, String methodName, ExecutableElement ee, SymbolKeys symbols) {
            if (matchesDirect(ownerFq, methodName)) {
                return true;
            }
            if ((subtypeOwnersByExactMethod.isEmpty() && wildcardSubtypeRules.isEmpty())
                    || ee == null || !(ee.getEnclosingElement() instanceof TypeElement te)) {
                return false;
            }
            var tm = te.asType();
            var exactOwners = subtypeOwnersByExactMethod.get(methodName);
            if (exactOwners != null) {
                for (var superOwner : exactOwners) {
                    if (symbols.isSubtypeOf(tm, superOwner)) {
                        return true;
                    }
                }
            }
            for (var sr : wildcardSubtypeRules) {
                if (sr.rule().matchesMethod(methodName) && symbols.isSubtypeOf(tm, sr.superOwner())) {
                    return true;
                }
            }
            return false;
        }
    }

    TimeCallFact detectTimeCall(
            String fromDeclKey,
            String ownerFq,
            String methodName,
            MethodInvocationTree node,
            TreePath callPath,
            Pos pos
    ) {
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
        } else if (isInsidePollingLoop(callPath) || isInsideWorkerTask(callPath) || isInTimeoutOrNoAssertTest(callPath)) {
            return null;
        }
        return new TimeCallFact(fromDeclKey, pos, ownerFq + "." + methodName, kind);
    }

    TimeCallFact detectTimeConstructor(
            String fromDeclKey,
            String ownerFq,
            NewClassTree node,
            TreePath callPath,
            Pos pos
    ) {
        if (node.getArguments().isEmpty()
                && wallClockCallMatcher.matchesDirect(ownerFq, "<init>")
                && isInsideAssertion(callPath)) {
            return new TimeCallFact(fromDeclKey, pos, ownerFq + ".<init>", TimeCallKind.WALL_CLOCK);
        }
        return null;
    }

    private static boolean isZeroDurationArg(List<? extends ExpressionTree> args) {
        if (args.size() == 1) {
            var arg = args.get(0);
            if (isZeroLiteral(arg)) {
                return true;
            }
            if (arg instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals("ZERO")) {
                return true;
            }
            return arg instanceof IdentifierTree id && id.getName().contentEquals("ZERO");
        }
        if (args.size() == 2) {
            return isZeroLiteral(args.get(0)) && isZeroLiteral(args.get(1));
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
                var name = extractSimpleCallName(mi).toLowerCase(Locale.ROOT);
                if (isAssertCallName(name)) {
                    return true;
                }
                if (isAssertMatcherCallName(name) && receiverStartsWithAssert(mi)) {
                    return true;
                }
                if (isTimeOrMatcherCallName(name)) {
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
        return lower.startsWith("assert") || lower.startsWith("expect")
                || lower.startsWith("should") || lower.startsWith("verify") || lower.equals("fail");
    }

    private static boolean isAssertMatcherCallName(String lower) {
        return lower.equals("isbefore") || lower.equals("isafter") || lower.equals("isbetween")
                || lower.startsWith("islessthan") || lower.startsWith("isgreaterthan")
                || lower.equals("isequalto") || lower.equals("isnotequalto") || lower.equals("iscloseto")
                || lower.equals("isbeforeorequalto") || lower.equals("isafterorequalto");
    }

    private static boolean isTimeOrMatcherCallName(String lower) {
        return isAssertMatcherCallName(lower)
                || lower.startsWith("plus") || lower.startsWith("minus")
                || lower.equals("compareto") || lower.equals("between")
                || lower.equals("toepochmilli") || lower.equals("getepochsecond")
                || lower.equals("gettime") || lower.equals("gettimeinmillis")
                || lower.equals("millis") || lower.equals("instant")
                || lower.equals("truncatedto") || lower.equals("atzone") || lower.equals("atoffset")
                || lower.equals("toinstant") || lower.startsWith("tolocaldate")
                || lower.equals("equalto") || lower.startsWith("lessthan") || lower.startsWith("greaterthan")
                || lower.equals("within");
    }

    private static boolean receiverStartsWithAssert(MethodInvocationTree mi) {
        ExpressionTree cur = mi;
        while (cur instanceof MethodInvocationTree call) {
            if (isAssertCallName(extractSimpleCallName(call).toLowerCase(Locale.ROOT))) {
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
        MethodTree enclosing = null;
        for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                enclosing = mt;
                break;
            }
        }
        if (enclosing == null || enclosing.getModifiers() == null) {
            return false;
        }
        var isAnnotatedTest = false;
        for (var a : enclosing.getModifiers().getAnnotations()) {
            var sn = SymbolKeys.simpleTreeName(a.getAnnotationType());
            if (sn.equals("Timeout")) {
                return true;
            }
            if (sn.equals("Test") || sn.equals("ParameterizedTest")
                    || sn.equals("RepeatedTest") || sn.equals("TestFactory")) {
                isAnnotatedTest = true;
                if (!a.getArguments().isEmpty() && a.toString().toLowerCase(Locale.ROOT).contains("timeout")) {
                    return true;
                }
            }
        }
        if (!isAnnotatedTest || enclosing.getBody() == null) {
            return false;
        }
        return !containsAssertion(enclosing.getBody());
    }

    private static boolean containsAssertion(BlockTree body) {
        return new TreePredicateScanner() {
            @Override
            public Void visitAssert(AssertTree node, Void p) {
                return markFound();
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var name = extractSimpleCallName(node).toLowerCase(Locale.ROOT);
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
            if (leaf instanceof ForLoopTree fl && containsEarlyExit(fl.getStatement())) {
                return true;
            }
            if (leaf instanceof MethodTree) {
                break;
            }
        }
        return false;
    }

    private static boolean isInsideWorkerTask(TreePath callPath) {
        for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof LambdaExpressionTree) {
                var parent = p.getParentPath() != null ? p.getParentPath().getLeaf() : null;
                if (parent instanceof MethodInvocationTree mi) {
                    var m = extractSimpleCallName(mi).toLowerCase(Locale.ROOT);
                    if (m.startsWith("asserttimeout")) {
                        return true;
                    }
                    if (m.startsWith("assert")) {
                        continue;
                    }
                }
                return true;
            } else if (leaf instanceof ClassTree ct && ct.getSimpleName().length() == 0) {
                return true;
            } else if (leaf instanceof MethodTree) {
                break;
            }
        }
        return false;
    }

    private static boolean containsEarlyExit(StatementTree st) {
        if (st == null) {
            return false;
        }
        return new TreePredicateScanner() {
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

    private static String extractSimpleCallName(MethodInvocationTree mi) {
        return switch (mi.getMethodSelect()) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> "";
        };
    }

    boolean isBlockingCall(String ownerFq, String methodName, ExecutableElement ee) {
        if (nonBlockingMatcher.matchesWithSubtypes(ownerFq, methodName, ee, symbols)) {
            return false;
        }
        return blockingMatcher.matchesWithSubtypes(ownerFq, methodName, ee, symbols);
    }

    private AsyncContext detectReactiveType(String fqName) {
        if (!reactiveTypeMatcher.matches(fqName)) {
            return null;
        }
        return classifyAsyncContext(fqName);
    }

    private static AsyncContext classifyAsyncContext(String fqName) {
        if (fqName.startsWith("reactor.")) return AsyncContext.REACTOR;
        if (fqName.startsWith("io.reactivex.")) return AsyncContext.RXJAVA;
        if (fqName.startsWith("io.smallrye.mutiny.")) return AsyncContext.MUTINY;
        if (fqName.startsWith("io.netty.")) return AsyncContext.NETTY;
        if (fqName.startsWith("io.vertx.")) return AsyncContext.VERTX;
        return AsyncContext.ASYNC;
    }

    AsyncContext detectMethodAsyncContext(ExecutableElement ee, List<String> overridden) {
        for (var ov : overridden) {
            if (asyncHandlerMatcher.matches(ov)) {
                return classifyAsyncContext(ov);
            }
        }
        return detectReactiveType(symbols.erasedTypeName(ee.getReturnType()));
    }

    AsyncContext detectInvocationAsyncContext(String ownerFq, String methodName, MethodInvocationTree node) {
        var reactive = detectReactiveType(ownerFq);
        if (reactive != null) return reactive;
        if (ownerFq.equals("java.util.concurrent.CompletableFuture") && node.getArguments().size() == 1) {
            if (methodName.equals("supplyAsync") || methodName.equals("runAsync")
                    || methodName.startsWith("thenApply") || methodName.startsWith("thenAccept")
                    || methodName.startsWith("thenCompose") || methodName.startsWith("thenRun")) {
                return AsyncContext.COMPLETABLE_FUTURE;
            }
        }
        if (asyncCallbackMatcher.matches(ownerFq)) {
            return classifyAsyncContext(ownerFq);
        }
        return null;
    }

    boolean isUpstreamBlockingSchedulerSwitch(String methodName, MethodInvocationTree node) {
        if (blockingOffloadMethods.contains(methodName)) {
            return true;
        }
        if (blockingSchedulerMethods.contains(methodName) && !DOWNSTREAM_SCHEDULER_METHODS.contains(methodName)) {
            return argsSpecifyBlockingScheduler(node.getArguments());
        }
        return false;
    }

    boolean hasDownstreamBlockingSchedulerInReceiver(MethodInvocationTree node) {
        if (!(node.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        ExpressionTree cur = ms.getExpression();
        while (cur != null) {
            if (cur instanceof ParenthesizedTree pt) {
                cur = pt.getExpression();
                continue;
            }
            if (!(cur instanceof MethodInvocationTree call)) {
                break;
            }
            var callName = extractSimpleCallName(call);
            if (DOWNSTREAM_SCHEDULER_METHODS.contains(callName)) {
                return argsSpecifyBlockingScheduler(call.getArguments());
            }
            if (call.getMethodSelect() instanceof MemberSelectTree callMs) {
                cur = callMs.getExpression();
            } else {
                break;
            }
        }
        return false;
    }

    private boolean argsSpecifyBlockingScheduler(List<? extends ExpressionTree> args) {
        if (args.isEmpty() || blockingSchedulerTokens.isEmpty()) {
            return false;
        }
        return new TreePredicateScanner() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                var name = node.getName().toString();
                for (var tok : blockingSchedulerTokens) {
                    if (tok.receiverSimpleName() == null && name.contains(tok.memberOrToken())) {
                        return markFound();
                    }
                }
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void p) {
                var name = node.getIdentifier().toString();
                for (var tok : blockingSchedulerTokens) {
                    if (tok.receiverSimpleName() == null) {
                        if (name.contains(tok.memberOrToken())) {
                            return markFound();
                        }
                    } else if (name.equals(tok.memberOrToken())
                            && endsWithName(node.getExpression(), tok.receiverSimpleName())) {
                        return markFound();
                    }
                }
                return super.visitMemberSelect(node, p);
            }
        }.matchesAny(args);
    }

    private static boolean endsWithName(ExpressionTree expr, String name) {
        return (expr instanceof IdentifierTree id && id.getName().contentEquals(name))
                || (expr instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals(name));
    }

    boolean isVirtualThreadStartCall(String ownerFq, String methodName, MethodInvocationTree node) {
        if (ownerFq.equals("java.lang.Thread") && methodName.equals("startVirtualThread")) {
            return true;
        }
        return (methodName.equals("start") || methodName.equals("unstarted"))
                && receiverChainContainsCall(node, "ofVirtual");
    }

    boolean isVirtualThreadExecutorFactory(String ownerFq, String methodName) {
        return ownerFq.equals("java.util.concurrent.Executors")
                && methodName.equals("newVirtualThreadPerTaskExecutor");
    }

    private static boolean receiverChainContainsCall(MethodInvocationTree node, String targetMethodName) {
        if (!(node.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        ExpressionTree cur = ms.getExpression();
        while (cur != null) {
            if (cur instanceof ParenthesizedTree pt) {
                cur = pt.getExpression();
                continue;
            }
            if (!(cur instanceof MethodInvocationTree call)) {
                break;
            }
            if (extractSimpleCallName(call).equals(targetMethodName)) {
                return true;
            }
            if (call.getMethodSelect() instanceof MemberSelectTree callMs) {
                cur = callMs.getExpression();
            } else {
                break;
            }
        }
        return false;
    }
}
