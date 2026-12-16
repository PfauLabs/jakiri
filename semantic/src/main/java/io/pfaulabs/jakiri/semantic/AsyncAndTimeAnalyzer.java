package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import io.pfaulabs.jakiri.semantic.Facts.AsyncContext;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallKind;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import lombok.RequiredArgsConstructor;

/**
 * Classifies async contexts, blocking calls (with Java 21+ Virtual Threads and reactive scheduler
 * awareness), and wall-clock / sleep calls for {@code blocking-in-async} and {@code time-in-test}.
 */
@RequiredArgsConstructor
final class AsyncAndTimeAnalyzer {
    private static final Set<String> WALL_CLOCK_TYPES = Set.of(
            "java.time.Instant",
            "java.time.LocalDateTime",
            "java.time.LocalDate",
            "java.time.LocalTime",
            "java.time.ZonedDateTime",
            "java.time.OffsetDateTime",
            "java.time.OffsetTime"
    );

    private static final Set<String> BLOCKING_STATIC_OWNERS = Set.of(
            "java.nio.file.Files",
            "java.sql.DriverManager"
    );

    private static final Set<String> BLOCKING_INSTANCE_OWNERS = Set.of(
            "java.io.InputStream",
            "java.io.OutputStream",
            "java.io.Reader",
            "java.io.Writer",
            "java.io.RandomAccessFile",
            "java.net.HttpURLConnection",
            "java.net.URLConnection",
            "java.net.Socket",
            "java.net.ServerSocket",
            "java.sql.Statement",
            "java.sql.PreparedStatement",
            "java.sql.CallableStatement",
            "java.util.concurrent.BlockingQueue"
    );

    private final SymbolKeys symbols;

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
        if ((ownerFq.equals("java.lang.Thread") || ownerFq.equals("java.util.concurrent.TimeUnit"))
                && methodName.equals("sleep")) {
            if (isZeroDurationArg(node.getArguments())) return null;
            kind = TimeCallKind.SLEEP;
        } else if (ownerFq.equals("java.util.concurrent.locks.LockSupport")
                && (methodName.equals("parkNanos") || methodName.equals("parkUntil"))) {
            kind = TimeCallKind.SLEEP;
        } else if ((WALL_CLOCK_TYPES.contains(ownerFq) && methodName.equals("now") && argCount == 0)
                || (ownerFq.equals("java.lang.System") && methodName.equals("currentTimeMillis"))) {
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

    private static boolean isZeroDurationArg(List<? extends ExpressionTree> args) {
        if (args.size() == 1 && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof Number n) {
            return n.longValue() == 0L;
        }
        return false;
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
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitAssert(AssertTree node, Void p) {
                found[0] = true;
                return null;
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var name = extractSimpleCallName(node).toLowerCase(Locale.ROOT);
                if (isAssertCallName(name) || name.startsWith("check")) {
                    found[0] = true;
                    return null;
                }
                return super.visitMethodInvocation(node, p);
            }
        }.scan(body, null);
        return found[0];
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
                        // Keep recall for assertDoesNotThrow(() -> { Thread.sleep(50); ... })
                        continue;
                    }
                }
                // Any other lambda callback (executors, HTTP stubs, lock callbacks, Mockito answers)
                return true;
            } else if (leaf instanceof ClassTree ct && ct.getSimpleName().length() == 0) {
                // Anonymous Runnable / Callable / Thread / callback
                return true;
            } else if (leaf instanceof MethodTree) {
                break;
            }
        }
        return false;
    }

    private static boolean containsEarlyExit(StatementTree st) {
        if (st == null) return false;
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitBreak(BreakTree node, Void p) {
                found[0] = true;
                return null;
            }

            @Override
            public Void visitReturn(ReturnTree node, Void p) {
                found[0] = true;
                return null;
            }
        }.scan(st, null);
        return found[0];
    }

    private static String extractSimpleCallName(MethodInvocationTree mi) {
        return switch (mi.getMethodSelect()) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> "";
        };
    }

    boolean isBlockingCall(String ownerFq, String methodName, ExecutableElement ee) {
        if (ownerFq.equals("java.lang.Thread") && methodName.equals("sleep")) return true;
        if (ownerFq.equals("java.util.concurrent.TimeUnit") && methodName.equals("sleep")) return true;
        if (BLOCKING_STATIC_OWNERS.contains(ownerFq)) {
            return !methodName.equals("exists") && !methodName.equals("isDirectory");
        }
        if (ownerFq.equals("java.util.concurrent.Future") && methodName.equals("get")) return true;
        if (ownerFq.equals("java.util.concurrent.CompletableFuture") && (methodName.equals("get") || methodName.equals("join"))) return true;
        if (ownerFq.equals("java.util.concurrent.CountDownLatch") && methodName.equals("await")) return true;
        if (ownerFq.equals("java.util.concurrent.Semaphore") && methodName.equals("acquire")) return true;
        if (ownerFq.equals("java.net.http.HttpClient") && methodName.equals("send")) return true;
        if (BLOCKING_INSTANCE_OWNERS.contains(ownerFq)) {
            return methodName.startsWith("read") || methodName.startsWith("write")
                    || methodName.startsWith("execute") || methodName.equals("connect")
                    || methodName.equals("accept") || methodName.equals("getResponseCode")
                    || methodName.equals("getInputStream") || methodName.equals("take")
                    || methodName.equals("put");
        }
        if (ee.getEnclosingElement() instanceof TypeElement te) {
            var tm = te.asType();
            if ((methodName.startsWith("read") || methodName.startsWith("write") || methodName.startsWith("execute"))
                    && (symbols.isSubtypeOf(tm, "java.io.InputStream")
                    || symbols.isSubtypeOf(tm, "java.io.OutputStream")
                    || symbols.isSubtypeOf(tm, "java.io.Reader")
                    || symbols.isSubtypeOf(tm, "java.io.Writer")
                    || symbols.isSubtypeOf(tm, "java.sql.Statement"))) {
                return true;
            }
        }
        return false;
    }

    private static AsyncContext detectReactiveType(String fqName) {
        if (fqName.equals("reactor.core.publisher.Mono") || fqName.equals("reactor.core.publisher.Flux")) {
            return AsyncContext.REACTOR;
        }
        if (fqName.startsWith("io.reactivex.")) return AsyncContext.RXJAVA;
        if (fqName.startsWith("io.smallrye.mutiny.")) return AsyncContext.MUTINY;
        return null;
    }

    AsyncContext detectMethodAsyncContext(ExecutableElement ee, List<String> overridden) {
        for (var ov : overridden) {
            if (ov.startsWith("io.netty.channel.")) return AsyncContext.NETTY;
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
        if (ownerFq.startsWith("io.vertx.core.")) return AsyncContext.VERTX;
        return null;
    }

    boolean isBlockingSchedulerSwitch(String methodName, MethodInvocationTree node) {
        if (methodName.equals("executeBlocking")) {
            return true;
        }
        if (methodName.equals("subscribeOn") || methodName.equals("publishOn")
                || methodName.equals("runSubscriptionOn")) {
            return argsSpecifyBlockingScheduler(node.getArguments());
        }
        return false;
    }

    private static boolean argsSpecifyBlockingScheduler(List<? extends ExpressionTree> args) {
        if (args.isEmpty()) return false;
        var found = new boolean[]{false};
        var scanner = new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (found[0]) return null;
                return super.scan(tree, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                var name = node.getName();
                if (name.length() >= 14 && name.toString().contains("boundedElastic")) {
                    found[0] = true;
                }
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void p) {
                var name = node.getIdentifier();
                if (name.length() >= 14 && name.toString().contains("boundedElastic")) {
                    found[0] = true;
                    return null;
                }
                if (name.contentEquals("io") && endsWithName(node.getExpression(), "Schedulers")) {
                    found[0] = true;
                    return null;
                }
                if (name.contentEquals("getDefaultWorkerPool")
                        && endsWithName(node.getExpression(), "Infrastructure")) {
                    found[0] = true;
                    return null;
                }
                return super.visitMemberSelect(node, p);
            }
        };
        for (var arg : args) {
            scanner.scan(arg, null);
            if (found[0]) return true;
        }
        return false;
    }

    private static boolean endsWithName(ExpressionTree expr, String name) {
        return (expr instanceof IdentifierTree id && id.getName().contentEquals(name))
                || (expr instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals(name));
    }

    boolean isVirtualThreadInvocation(String ownerFq, String methodName) {
        return (ownerFq.equals("java.lang.Thread")
                && (methodName.equals("startVirtualThread") || methodName.equals("ofVirtual")))
                || (ownerFq.equals("java.util.concurrent.Executors")
                && methodName.equals("newVirtualThreadPerTaskExecutor"));
    }
}
