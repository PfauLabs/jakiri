package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.jakiri.semantic.Facts.AsyncContext;
import io.pfaulabs.jakiri.semantic.Facts.BlockingCallFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import org.jspecify.annotations.Nullable;

/**
 * Classifies async contexts and blocking calls (with Java 21+ Virtual Threads, reactive scheduler,
 * and {@code CompletableFuture.allOf} awareness) for {@code blocking-in-async}, driven declaratively
 * by {@link SemanticModels}.
 */
final class AsyncBlockingAnalyzer {
    private static final Set<String> DOWNSTREAM_SCHEDULER_METHODS = Set.of("publishOn", "observeOn", "emitOn");
    private static final Set<String> EXECUTOR_SUBMIT_METHODS = Set.of("submit", "execute", "invokeAll", "invokeAny");

    private final Trees trees;
    private final SymbolKeys symbols;
    private final CallMatcher blockingMatcher;
    private final CallMatcher nonBlockingMatcher;
    private final FqMatcher reactiveTypeMatcher;
    private final FqMatcher asyncCallbackMatcher;
    private final FqMatcher asyncHandlerMatcher;
    private final Set<String> blockingOffloadMethods;
    private final Set<String> blockingSchedulerMethods;
    private final List<SchedulerToken> blockingSchedulerTokens;

    AsyncBlockingAnalyzer(Trees trees, SymbolKeys symbols, SemanticModels models) {
        this.trees = trees;
        this.symbols = symbols;
        this.blockingMatcher = CallMatcher.compile(models.blockingCalls());
        this.nonBlockingMatcher = CallMatcher.compile(models.nonBlockingCalls());
        this.reactiveTypeMatcher = FqMatcher.compile(models.reactiveTypes());
        this.asyncCallbackMatcher = FqMatcher.compile(models.asyncCallbackOwners());
        this.asyncHandlerMatcher = FqMatcher.compile(models.asyncHandlerSupertypes());
        this.blockingOffloadMethods = models.blockingOffloadMethods();
        this.blockingSchedulerMethods = models.blockingSchedulerMethods();
        this.blockingSchedulerTokens = models.blockingSchedulerTokens().stream()
                .map(SchedulerToken::parse)
                .toList();
    }

    AsyncWalkState newWalkState() {
        return new AsyncWalkState();
    }

    private record SchedulerToken(@Nullable String receiverSimpleName, String memberOrToken) {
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

    record CallMatcher(
            Map<String, MethodRule> byOwner,
            Map<String, List<String>> subtypeOwnersByExactMethod,
            List<SubtypeRule> wildcardSubtypeRules) {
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
                    prefixByOwner
                            .computeIfAbsent(owner, k -> new TreeSet<>())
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
                    exactSubtypes
                            .computeIfAbsent(method, k -> new ArrayList<>())
                            .add(owner);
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
                    || !(ee.getEnclosingElement() instanceof TypeElement te)) {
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

    private record InvocationFrame(
            boolean pushedAsync,
            @Nullable AsyncContext callbackArgsAsync,
            boolean entersBlocking,
            boolean entersVirtual,
            boolean downstreamBlockingArgs) {}

    private static boolean isDeferredCallbackArg(ExpressionTree expr) {
        var unwrapped = AstTrees.unwrapParensAndCasts(expr);
        return unwrapped instanceof LambdaExpressionTree
                || unwrapped instanceof MemberReferenceTree
                || (unwrapped instanceof NewClassTree nc && nc.getClassBody() != null);
    }

    /**
     * Per-file traversal state tracking active async contexts, blocking-scheduler offload depth,
     * virtual-thread execution depth, virtual-thread executor variables (keyed by {@link Element}
     * to avoid variable-name shadowing bugs), and per-method {@code CompletableFuture.allOf} presence.
     */
    final class AsyncWalkState {
        private final Deque<AsyncContext> asyncStack = new ArrayDeque<>();
        private final Set<Element> virtualThreadExecutors = new HashSet<>();
        private final Map<MethodTree, Boolean> methodHasAllOf = new HashMap<>();
        private int blockingSchedulerDepth;
        private int virtualThreadDepth;

        boolean enterMethod(ExecutableElement ee, List<String> overridden) {
            var methodAsync = detectMethodAsyncContext(ee, overridden);
            if (methodAsync != null) {
                asyncStack.push(methodAsync);
                return true;
            }
            return false;
        }

        void exitMethod(boolean pushed) {
            if (pushed) {
                asyncStack.pop();
            }
        }

        void recordVirtualThreadExecutorIfApplicable(VariableTree node, Element el, TreePath varPath) {
            if (node.getInitializer() != null
                    && isVirtualThreadExecutorInit(new TreePath(varPath, node.getInitializer()))) {
                virtualThreadExecutors.add(el);
            }
        }

        void walkInvocation(
                String ownerFq,
                String methodName,
                MethodInvocationTree node,
                TreePath callPath,
                Consumer<Tree> scanChild,
                Runnable defaultWalk) {
            var frame = enterInvocation(ownerFq, methodName, node, callPath);
            try {
                if (frame.downstreamBlockingArgs() || frame.callbackArgsAsync() != null) {
                    for (var ta : node.getTypeArguments()) {
                        scanChild.accept(ta);
                    }
                    scanChild.accept(node.getMethodSelect());
                    if (frame.downstreamBlockingArgs()) {
                        blockingSchedulerDepth++;
                    }
                    try {
                        var callbackAsync = frame.callbackArgsAsync();
                        if (callbackAsync != null) {
                            for (var arg : node.getArguments()) {
                                if (isDeferredCallbackArg(arg)) {
                                    asyncStack.push(callbackAsync);
                                    try {
                                        scanChild.accept(arg);
                                    } finally {
                                        asyncStack.pop();
                                    }
                                } else {
                                    scanChild.accept(arg);
                                }
                            }
                        } else {
                            for (var arg : node.getArguments()) {
                                scanChild.accept(arg);
                            }
                        }
                    } finally {
                        if (frame.downstreamBlockingArgs()) {
                            blockingSchedulerDepth--;
                        }
                    }
                } else {
                    defaultWalk.run();
                }
            } finally {
                exitInvocation(frame);
            }
        }

        private InvocationFrame enterInvocation(
                String ownerFq, String methodName, MethodInvocationTree node, TreePath callPath) {
            var directAsync = detectDirectInvocationAsyncContext(ownerFq, methodName, node);
            var callbackArgsAsync = directAsync == null ? detectCallbackInvocationAsyncContext(ownerFq) : null;
            var entersBlocking = isUpstreamBlockingSchedulerSwitch(methodName, node);
            var downstreamBlockingArgs = !entersBlocking
                    && (!asyncStack.isEmpty() || directAsync != null || callbackArgsAsync != null)
                    && hasDownstreamBlockingSchedulerInReceiver(node);
            var entersVirtual = isVirtualThreadStartCall(ownerFq, methodName, node)
                    || isVirtualThreadExecutorCall(methodName, node, callPath);

            if (directAsync != null) asyncStack.push(directAsync);
            if (entersBlocking) blockingSchedulerDepth++;
            if (entersVirtual) virtualThreadDepth++;
            return new InvocationFrame(
                    directAsync != null, callbackArgsAsync, entersBlocking, entersVirtual, downstreamBlockingArgs);
        }

        private void exitInvocation(InvocationFrame frame) {
            if (frame.entersVirtual()) virtualThreadDepth--;
            if (frame.entersBlocking()) blockingSchedulerDepth--;
            if (frame.pushedAsync()) asyncStack.pop();
        }

        @Nullable BlockingCallFact detectBlockingCall(
                @Nullable String fromDeclKey,
                String ownerFq,
                String methodName,
                ExecutableElement ee,
                TreePath callPath,
                Pos pos) {
            var activeAsync = asyncStack.peek();
            if (activeAsync == null
                    || !isBlockingCall(ownerFq, methodName, ee)
                    || isCompletedAllOfJoin(ownerFq, methodName, callPath)) {
                return null;
            }
            return new BlockingCallFact(
                    fromDeclKey,
                    pos,
                    ownerFq + "." + methodName,
                    activeAsync,
                    blockingSchedulerDepth > 0,
                    virtualThreadDepth > 0);
        }

        private boolean isVirtualThreadExecutorCall(String methodName, MethodInvocationTree node, TreePath callPath) {
            if (!EXECUTOR_SUBMIT_METHODS.contains(methodName)
                    || !(node.getMethodSelect() instanceof MemberSelectTree ms)) {
                return false;
            }
            var recvPath = AstTrees.unwrapParensPath(new TreePath(new TreePath(callPath, ms), ms.getExpression()));
            if (recvPath.getLeaf() instanceof IdentifierTree) {
                var el = trees.getElement(recvPath);
                return el != null && virtualThreadExecutors.contains(el);
            }
            return isVirtualThreadExecutorInit(recvPath);
        }

        private boolean isVirtualThreadExecutorInit(TreePath exprPath) {
            var unwrapped = AstTrees.unwrapParensPath(exprPath);
            return unwrapped.getLeaf() instanceof MethodInvocationTree
                    && trees.getElement(unwrapped) instanceof ExecutableElement ee
                    && isVirtualThreadExecutorFactory(
                            SymbolKeys.enclosingTypeFq(ee), ee.getSimpleName().toString());
        }

        private boolean isCompletedAllOfJoin(String ownerFq, String methodName, TreePath callPath) {
            if (!ownerFq.equals("java.util.concurrent.CompletableFuture")
                    || (!methodName.equals("join") && !methodName.equals("get"))) {
                return false;
            }
            // Classic Java idiom: CompletableFuture.allOf(...).thenApply(v ->
            // list.stream().map(CompletableFuture::join)...) — also handles anonymous class callbacks.
            for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
                var leaf = p.getLeaf();
                if (leaf instanceof MethodTree mt) {
                    var body = mt.getBody();
                    if (body != null && methodHasAllOf.computeIfAbsent(mt, m -> containsCompletableFutureAllOf(body))) {
                        return true;
                    }
                } else if (leaf instanceof ClassTree ct && !ct.getSimpleName().isEmpty()) {
                    break;
                }
            }
            return false;
        }
    }

    boolean isBlockingCall(String ownerFq, String methodName, ExecutableElement ee) {
        if (nonBlockingMatcher.matchesWithSubtypes(ownerFq, methodName, ee, symbols)) {
            return false;
        }
        return blockingMatcher.matchesWithSubtypes(ownerFq, methodName, ee, symbols);
    }

    private @Nullable AsyncContext detectReactiveType(String fqName) {
        return reactiveTypeMatcher.matches(fqName) ? classifyAsyncContext(fqName) : null;
    }

    private static AsyncContext classifyAsyncContext(String fqName) {
        if (fqName.startsWith("reactor.")) return AsyncContext.REACTOR;
        if (fqName.startsWith("io.reactivex.")) return AsyncContext.RXJAVA;
        if (fqName.startsWith("io.smallrye.mutiny.")) return AsyncContext.MUTINY;
        if (fqName.startsWith("io.netty.")) return AsyncContext.NETTY;
        if (fqName.startsWith("io.vertx.")) return AsyncContext.VERTX;
        return AsyncContext.ASYNC;
    }

    private @Nullable AsyncContext detectMethodAsyncContext(ExecutableElement ee, List<String> overridden) {
        for (var ov : overridden) {
            var hash = ov.indexOf('#');
            var ownerFq = hash > 0 ? ov.substring(0, hash) : ov;
            if (asyncHandlerMatcher.matches(ownerFq) && isValidAsyncHandlerOwner(ownerFq)) {
                return classifyAsyncContext(ownerFq);
            }
        }
        return detectReactiveType(symbols.erasedTypeName(ee.getReturnType()));
    }

    private boolean isValidAsyncHandlerOwner(String ownerFq) {
        if (ownerFq.startsWith("io.netty.channel.")) {
            return symbols.isTypeSubtypeOf(ownerFq, "io.netty.channel.ChannelHandler");
        }
        return true;
    }

    private @Nullable AsyncContext detectDirectInvocationAsyncContext(
            String ownerFq, String methodName, MethodInvocationTree node) {
        var reactive = detectReactiveType(ownerFq);
        if (reactive != null) return reactive;
        if (ownerFq.equals("java.util.concurrent.CompletableFuture")
                && node.getArguments().size() == 1) {
            if (methodName.equals("supplyAsync")
                    || methodName.equals("runAsync")
                    || methodName.startsWith("thenApply")
                    || methodName.startsWith("thenAccept")
                    || methodName.startsWith("thenCompose")
                    || methodName.startsWith("thenRun")) {
                return AsyncContext.COMPLETABLE_FUTURE;
            }
        }
        return null;
    }

    private @Nullable AsyncContext detectCallbackInvocationAsyncContext(String ownerFq) {
        return asyncCallbackMatcher.matches(ownerFq) ? classifyAsyncContext(ownerFq) : null;
    }

    private boolean isUpstreamBlockingSchedulerSwitch(String methodName, MethodInvocationTree node) {
        if (blockingOffloadMethods.contains(methodName)) {
            return true;
        }
        if (blockingSchedulerMethods.contains(methodName) && !DOWNSTREAM_SCHEDULER_METHODS.contains(methodName)) {
            return argsSpecifyBlockingScheduler(node.getArguments());
        }
        return false;
    }

    private boolean hasDownstreamBlockingSchedulerInReceiver(MethodInvocationTree node) {
        var call = findReceiverCall(node, DOWNSTREAM_SCHEDULER_METHODS::contains);
        return call != null && argsSpecifyBlockingScheduler(call.getArguments());
    }

    private boolean argsSpecifyBlockingScheduler(List<? extends ExpressionTree> args) {
        if (args.isEmpty() || blockingSchedulerTokens.isEmpty()) {
            return false;
        }
        return new AstTrees.PredicateScanner() {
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
                            && tok.receiverSimpleName().equals(AstTrees.simpleReceiverName(node.getExpression()))) {
                        return markFound();
                    }
                }
                return super.visitMemberSelect(node, p);
            }
        }.matchesAny(args);
    }

    private static boolean isVirtualThreadStartCall(String ownerFq, String methodName, MethodInvocationTree node) {
        if (ownerFq.equals("java.lang.Thread") && methodName.equals("startVirtualThread")) {
            return true;
        }
        return (methodName.equals("start") || methodName.equals("unstarted"))
                && findReceiverCall(node, "ofVirtual"::equals) != null;
    }

    private static boolean isVirtualThreadExecutorFactory(String ownerFq, String methodName) {
        return ownerFq.equals("java.util.concurrent.Executors") && methodName.equals("newVirtualThreadPerTaskExecutor");
    }

    private static boolean containsCompletableFutureAllOf(BlockTree body) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && ms.getIdentifier().contentEquals("allOf")
                        && Objects.equals(AstTrees.simpleReceiverName(ms.getExpression()), "CompletableFuture")) {
                    return markFound();
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(body);
    }

    private static @Nullable MethodInvocationTree findReceiverCall(
            MethodInvocationTree node, Predicate<String> nameMatcher) {
        if (!(node.getMethodSelect() instanceof MemberSelectTree ms)) {
            return null;
        }
        var cur = AstTrees.unwrapParens(ms.getExpression());
        while (cur instanceof MethodInvocationTree call) {
            if (nameMatcher.test(AstTrees.simpleCallName(call))) {
                return call;
            }
            if (call.getMethodSelect() instanceof MemberSelectTree callMs) {
                cur = AstTrees.unwrapParens(callMs.getExpression());
            } else {
                break;
            }
        }
        return null;
    }
}
