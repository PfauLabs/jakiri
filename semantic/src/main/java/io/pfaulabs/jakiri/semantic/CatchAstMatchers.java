package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import lombok.experimental.UtilityClass;

/**
 * Pure AST matching and inspection helpers shared by {@link CatchAnalyzer}.
 */
@UtilityClass
final class CatchAstMatchers {
    static final Set<String> BENIGN_PROBE_EXCEPTIONS = Set.of(
            "java.lang.NumberFormatException",
            "java.time.DateTimeException",
            "java.time.format.DateTimeParseException",
            "java.net.URISyntaxException",
            "java.net.MalformedURLException",
            "java.text.ParseException",
            "java.lang.IllegalArgumentException",
            "java.nio.file.NoSuchFileException",
            "java.nio.file.InvalidPathException",
            "java.util.MissingResourceException",
            "java.nio.file.ClosedWatchServiceException",
            "java.nio.channels.ClosedSelectorException",
            "java.io.EOFException",
            "java.io.UTFDataFormatException",
            "java.io.FileNotFoundException",
            "java.lang.ClassNotFoundException",
            "java.lang.NoSuchMethodException",
            "java.lang.NoSuchFieldException");

    private static final Set<String> PROBE_METHOD_ONLY_EXCEPTIONS = Set.of(
            "java.lang.IllegalArgumentException", "java.net.UnknownHostException", "java.lang.ArithmeticException");

    private static final Set<String> STRICT_PARSE_EXCEPTIONS = Set.of(
            "java.lang.NumberFormatException",
            "java.time.format.DateTimeParseException",
            "java.net.URISyntaxException",
            "java.net.MalformedURLException",
            "java.text.ParseException",
            "java.nio.file.InvalidPathException");

    private static final Set<String> GENERIC_EXCEPTIONS = Set.of(
            "java.lang.Throwable",
            "java.lang.Exception",
            "java.lang.RuntimeException",
            "java.lang.Error",
            "java.lang.InterruptedException");

    private static final Set<String> CLEANUP_MEMBER_METHODS = Set.of(
            "close",
            "shutdown",
            "shutdownnow",
            "destroy",
            "disconnect",
            "stop",
            "cancel",
            "release",
            "delete",
            "evict",
            "invalidate",
            "flush");

    private static final Set<String> CLEANUP_LIFECYCLE_EXACT =
            Set.of("stop", "main", "onapplicationevent", "onshutdown");

    private static final List<String> CLEANUP_LIFECYCLE_PREFIXES =
            List.of("close", "cleanup", "shutdown", "destroy", "delete", "release", "flush", "evict", "invalidate");

    private static final Set<String> BOUNDARY_METHOD_ANNOTATIONS =
            Set.of("PreDestroy", "Scheduled", "EventListener", "AsyncEventListener", "StartupEvent");

    private static final Set<String> NON_REPORTING_MUTATION_METHODS = Set.of(
            "close",
            "closequietly",
            "cleanup",
            "shutdown",
            "shutdownnow",
            "destroy",
            "disconnect",
            "stop",
            "cancel",
            "release",
            "dispose",
            "unlock",
            "lock",
            "delete",
            "deleteifexists",
            "deletequietly",
            "deletedirectory",
            "flush",
            "clear",
            "reset",
            "evict",
            "evictall",
            "invalidate",
            "invalidateall",
            "remove",
            "removeall",
            "removeif",
            "retainall",
            "drain",
            "purge",
            "rewind",
            "flip",
            "compact",
            "trim",
            "trimtosize",
            "put",
            "putall",
            "putifabsent",
            "add",
            "addall",
            "set",
            "get",
            "getordefault",
            "contains",
            "containskey",
            "containsvalue",
            "size",
            "isempty",
            "offer",
            "poll",
            "peek",
            "pop",
            "push",
            "replace",
            "replaceall",
            "merge",
            "compute",
            "computeifabsent",
            "computeifpresent");

    private static final List<String> ERROR_REPORTING_METHOD_PREFIXES = List.of(
            "report",
            "send",
            "reply",
            "respond",
            "notify",
            "alert",
            "warn",
            "reject",
            "abort",
            "deny",
            "nack",
            "broadcast",
            "tell",
            "emit",
            "publish",
            "record",
            "log",
            "observe",
            "audit",
            "track",
            "capture");

    private static final List<String> ERROR_REPORTING_METHOD_SUBSTRINGS = List.of(
            "error",
            "fail",
            "exception",
            "notfound",
            "badrequest",
            "unauthorized",
            "forbidden",
            "unavailable",
            "timeout",
            "invalid",
            "missing",
            "warning",
            "problem",
            "violation",
            "diagnostic",
            "message",
            "feedback");

    private static final List<String> ERROR_REPORTING_COLLABORATOR_SUBSTRINGS = List.of(
            "report",
            "error",
            "fail",
            "exception",
            "alert",
            "notif",
            "reply",
            "replies",
            "respond",
            "response",
            "sender",
            "audience",
            "messenger",
            "callback",
            "observer",
            "listener",
            "metric",
            "telemetry",
            "monitor",
            "audit",
            "tracer",
            "diagnostic",
            "problem",
            "violation",
            "feedback",
            "http",
            "servlet",
            "exchange",
            "routingcontext");

    private static final Set<String> FLUENT_LOG_METHODS = Set.of("atinfo", "atwarn", "aterror", "atdebug", "attrace");

    private static final Set<String> ALWAYS_PURE_METHODS = Set.of(
            "toString",
            "hashCode",
            "equals",
            "getClass",
            "getMessage",
            "getLocalizedMessage",
            "getCause",
            "getStackTrace",
            "getSuppressed");

    private static final Set<String> PURE_LOCAL_TYPES = Set.of(
            "String",
            "StringBuilder",
            "StringBuffer",
            "ArrayList",
            "LinkedList",
            "HashSet",
            "LinkedHashSet",
            "TreeSet",
            "ArrayDeque",
            "HashMap",
            "LinkedHashMap",
            "TreeMap",
            "EnumMap",
            "EnumSet",
            "BitSet");

    private static final Set<String> PURE_JDK_IMMUTABLE_OWNERS = Set.of(
            "java.lang.String",
            "java.lang.Math",
            "java.lang.StrictMath",
            "java.lang.Boolean",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Character");

    private static final Set<String> PURE_COLLECTION_FACTORY_METHODS = Set.of("of", "copyOf", "ofEntries", "entry");

    private static final Set<String> PURE_COLLECTIONS_METHODS = Set.of(
            "emptyList",
            "emptySet",
            "emptyMap",
            "emptyIterator",
            "emptyListIterator",
            "emptyEnumeration",
            "emptyNavigableMap",
            "emptyNavigableSet",
            "emptySortedMap",
            "emptySortedSet",
            "singleton",
            "singletonList",
            "singletonMap",
            "nCopies");

    private static final Set<String> PURE_OPTIONAL_METHODS =
            Set.of("empty", "of", "ofNullable", "isPresent", "isEmpty", "get", "orElse");

    private static final Set<String> PURE_OBJECTS_METHODS = Set.of(
            "toString",
            "equals",
            "deepEquals",
            "hash",
            "hashCode",
            "isNull",
            "nonNull",
            "requireNonNullElse",
            "requireNonNullElseGet");

    static boolean receiverEndsWith(ExpressionTree recv, String suffix) {
        var name = AstTrees.simpleReceiverName(recv);
        return name != null && name.endsWith(suffix);
    }

    static void collectStringLiterals(ExpressionTree expr, List<String> out) {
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

    static boolean isExceptionMessageExpr(ExpressionTree expr, String catchVar, Set<String> messageVars) {
        return switch (AstTrees.unwrapParens(expr)) {
            case IdentifierTree id -> messageVars.contains(id.getName().toString());
            case MethodInvocationTree mi
            when mi.getMethodSelect() instanceof MemberSelectTree ms -> {
                var m = ms.getIdentifier().toString();
                var recv = ms.getExpression();
                yield ((m.equals("getMessage") || m.equals("getLocalizedMessage") || m.equals("toString"))
                                && mi.getArguments().isEmpty()
                                && isExceptionVarRef(recv, catchVar))
                        || ((m.equals("toLowerCase")
                                        || m.equals("toUpperCase")
                                        || m.equals("trim")
                                        || m.equals("strip"))
                                && isExceptionMessageExpr(recv, catchVar, messageVars));
            }
            default -> false;
        };
    }

    private static boolean isExceptionVarRef(ExpressionTree expr, String varName) {
        return switch (AstTrees.unwrapParens(expr)) {
            case IdentifierTree id -> id.getName().contentEquals(varName);
            case MethodInvocationTree mi
            when mi.getArguments().isEmpty()
                    && mi.getMethodSelect() instanceof MemberSelectTree ms
                    && ms.getIdentifier().contentEquals("getCause") -> isExceptionVarRef(ms.getExpression(), varName);
            default -> false;
        };
    }

    static boolean isCaseFolded(ExpressionTree expr, Set<String> caseFoldedVars) {
        return switch (AstTrees.unwrapParens(expr)) {
            case IdentifierTree id -> caseFoldedVars.contains(id.getName().toString());
            case MethodInvocationTree mi
            when mi.getMethodSelect() instanceof MemberSelectTree ms -> {
                var m = ms.getIdentifier().toString();
                yield m.equals("toLowerCase")
                        || m.equals("toUpperCase")
                        || isCaseFolded(ms.getExpression(), caseFoldedVars);
            }
            default -> false;
        };
    }

    static boolean isInBranchingOrCondition(TreePath path) {
        for (var p = path.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof IfTree
                    || leaf instanceof ConditionalExpressionTree
                    || leaf instanceof WhileLoopTree
                    || leaf instanceof DoWhileLoopTree
                    || leaf instanceof ReturnTree
                    || leaf instanceof VariableTree) {
                return true;
            }
            if (leaf instanceof ExpressionStatementTree || leaf instanceof BlockTree) {
                return false;
            }
        }
        return false;
    }

    static boolean isCleanupOrLifecycleMethodName(String lowerName) {
        return CLEANUP_LIFECYCLE_EXACT.contains(lowerName) || startsWithAny(lowerName, CLEANUP_LIFECYCLE_PREFIXES);
    }

    static boolean hasBoundaryMethodAnnotation(MethodTree mt) {
        if (mt.getModifiers() == null) {
            return false;
        }
        for (var a : mt.getModifiers().getAnnotations()) {
            if (BOUNDARY_METHOD_ANNOTATIONS.contains(SymbolKeys.simpleTreeName(a.getAnnotationType()))) {
                return true;
            }
        }
        return false;
    }

    static boolean isSingleCleanupCallBlock(BlockTree block) {
        var stmts = block.getStatements();
        return stmts.size() == 1
                && stmts.get(0) instanceof ExpressionStatementTree est
                && est.getExpression() instanceof MethodInvocationTree mi
                && isCleanupCall(mi);
    }

    static boolean containsCleanupCall(BlockTree block) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                return isCleanupCall(node) ? markFound() : super.visitMethodInvocation(node, p);
            }
        }.matches(block);
    }

    static boolean isCleanupCall(MethodInvocationTree node) {
        return switch (node.getMethodSelect()) {
            case MemberSelectTree ms -> {
                var lower = ms.getIdentifier().toString().toLowerCase(Locale.ROOT);
                yield CLEANUP_MEMBER_METHODS.contains(lower) || isDeleteMethodName(lower);
            }
            case IdentifierTree id -> {
                var lower = id.getName().toString().toLowerCase(Locale.ROOT);
                yield isDeleteMethodName(lower)
                        || lower.equals("close")
                        || lower.equals("cleanup")
                        || lower.equals("shutdown");
            }
            default -> false;
        };
    }

    private static boolean isDeleteMethodName(String lower) {
        return lower.endsWith("deleteifexists") || lower.endsWith("deletequietly") || lower.endsWith("deletedirectory");
    }

    static boolean isParseProbeContext(TreePath catchPath, List<String> caughtTypes, boolean returnsFallback) {
        if (!returnsFallback || caughtTypes.isEmpty()) {
            return false;
        }
        var benignType = BENIGN_PROBE_EXCEPTIONS.containsAll(caughtTypes);
        var probeMethodBenign = caughtTypes.stream()
                .allMatch(t -> BENIGN_PROBE_EXCEPTIONS.contains(t) || PROBE_METHOD_ONLY_EXCEPTIONS.contains(t));
        var specificNonGeneric = caughtTypes.stream().noneMatch(GENERIC_EXCEPTIONS::contains);
        var enclosing = AstTrees.enclosingMethod(catchPath);
        if (enclosing != null) {
            var name = enclosing.getName().toString().toLowerCase(Locale.ROOT);
            if (name.startsWith("try") && specificNonGeneric) {
                return true;
            }
            if (name.startsWith("is")
                    || name.startsWith("can")
                    || name.startsWith("has")
                    || name.contains("parse")
                    || name.contains("ornull")
                    || name.contains("optional")) {
                return probeMethodBenign;
            }
        }
        return benignType && caughtTypes.stream().noneMatch(PROBE_METHOD_ONLY_EXCEPTIONS::contains);
    }

    static boolean isInvertedParseProbeCatch(TreePath catchPath, List<String> caughtTypes) {
        if (caughtTypes.isEmpty() || !STRICT_PARSE_EXCEPTIONS.containsAll(caughtTypes)) {
            return false;
        }
        var parent = catchPath.getParentPath();
        if (parent == null || !(parent.getLeaf() instanceof TryTree tt)) {
            return false;
        }
        var block = tt.getBlock();
        if (block == null) {
            return false;
        }
        var stmts = block.getStatements();
        if (stmts.isEmpty()) {
            return false;
        }
        var last = stmts.getLast();
        return last instanceof ReturnTree
                || last instanceof BreakTree
                || last instanceof ContinueTree
                || last instanceof ThrowTree;
    }

    static boolean isFallbackReturn(ExpressionTree expr) {
        if (expr.getKind() == Tree.Kind.NULL_LITERAL) {
            return true;
        }
        if (expr instanceof LiteralTree lt) {
            var v = lt.getValue();
            return Objects.equals(v, false) || Objects.equals(v, 0) || Objects.equals(v, 0L) || Objects.equals(v, "");
        }
        return AstTrees.isEmptyCollectionOrOptionalFactory(expr);
    }

    static boolean isCompletedFutureOrStageCallAst(MethodInvocationTree mi) {
        if (!(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var method = ms.getIdentifier().toString();
        return (method.equals("completedFuture") || method.equals("completedStage"))
                && Objects.equals(AstTrees.simpleReceiverName(ms.getExpression()), "CompletableFuture");
    }

    static boolean restoresInterruptInEnclosingMethod(TreePath catchPath, BlockTree catchBlock) {
        // Recognizes the uninterruptible-loop idiom: catch records `interrupted = true` / `wasInterrupted.set(true)`
        // and the enclosing method restores `Thread.currentThread().interrupt()` in finally / after the loop.
        if (!mentionsInterrupt(catchBlock)) {
            return false;
        }
        var enclosing = AstTrees.enclosingMethod(catchPath);
        return enclosing != null && enclosing.getBody() != null && containsThreadInterrupt(enclosing.getBody());
    }

    private static boolean mentionsInterrupt(BlockTree block) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                return containsInterrupt(node.getName()) ? markFound() : null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void p) {
                return containsInterrupt(node.getIdentifier()) ? markFound() : super.visitMemberSelect(node, p);
            }

            @Override
            public Void visitVariable(VariableTree node, Void p) {
                return containsInterrupt(node.getName()) ? markFound() : super.visitVariable(node, p);
            }

            @Override
            public Void visitLiteral(LiteralTree node, Void p) {
                return node.getValue() instanceof String s && containsInterrupt(s) ? markFound() : null;
            }
        }.matches(block);
    }

    private static boolean containsInterrupt(CharSequence text) {
        return text.toString().toLowerCase(Locale.ROOT).contains("interrupt");
    }

    static boolean isCloneMethodCatch(TreePath catchPath, List<String> caughtTypes) {
        if (caughtTypes.size() != 1 || !caughtTypes.get(0).equals("java.lang.CloneNotSupportedException")) {
            return false;
        }
        var enclosing = AstTrees.enclosingMethod(catchPath);
        return enclosing != null && enclosing.getName().contentEquals("clone");
    }

    static boolean isConsolePrintCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi) || !(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        if (ms.getIdentifier().contentEquals("printStackTrace")) {
            return true;
        }
        var cur = ms.getExpression();
        while (true) {
            switch (cur) {
                case MemberSelectTree inner -> {
                    if (inner.getExpression() instanceof IdentifierTree id) {
                        return id.getName().contentEquals("System")
                                && (inner.getIdentifier().contentEquals("err")
                                        || inner.getIdentifier().contentEquals("out"));
                    }
                    cur = inner.getExpression();
                }
                case MethodInvocationTree innerCall -> cur = innerCall.getMethodSelect();
                case null, default -> {
                    return false;
                }
            }
        }
    }

    static boolean isStructuredLogCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)) return false;
        var cur = mi.getMethodSelect();
        while (cur != null) {
            switch (cur) {
                case MemberSelectTree ms -> {
                    var recv = ms.getExpression();
                    var recvName = AstTrees.simpleReceiverName(recv);
                    if (recvName != null && isLoggerName(recvName)) {
                        return true;
                    }
                    cur = recv;
                }
                case MethodInvocationTree innerCall -> {
                    var m = AstTrees.simpleCallName(innerCall).toLowerCase(Locale.ROOT);
                    if (FLUENT_LOG_METHODS.contains(m)
                            || m.equals("getlogger")
                            || m.equals("getlog")
                            || m.equals("logging")
                            || m.equals("getlogging")) {
                        return true;
                    }
                    cur = innerCall.getMethodSelect();
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    static boolean isThreadInterruptCall(ExpressionTree expr) {
        return expr instanceof MethodInvocationTree mi
                && mi.getArguments().isEmpty()
                && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("interrupt")
                && ms.getExpression() instanceof MethodInvocationTree curThread
                && curThread.getArguments().isEmpty()
                && curThread.getMethodSelect() instanceof MemberSelectTree ctMs
                && ctMs.getIdentifier().contentEquals("currentThread")
                && isThreadTypeExpr(ctMs.getExpression());
    }

    private static boolean isThreadTypeExpr(ExpressionTree expr) {
        if (expr instanceof IdentifierTree id) {
            return id.getName().contentEquals("Thread");
        }
        return expr instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("Thread")
                && ms.getExpression() instanceof MemberSelectTree langMs
                && langMs.getIdentifier().contentEquals("lang")
                && langMs.getExpression() instanceof IdentifierTree javaId
                && javaId.getName().contentEquals("java");
    }

    private static boolean containsThreadInterrupt(StatementTree st) {
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                return isThreadInterruptCall(node) ? markFound() : super.visitMethodInvocation(node, p);
            }
        }.matches(st);
    }

    static boolean isAlwaysPureMethodName(String methodName) {
        return ALWAYS_PURE_METHODS.contains(methodName);
    }

    static boolean isPureJdkMethod(String ownerFqName, String methodName) {
        if (PURE_JDK_IMMUTABLE_OWNERS.contains(ownerFqName)) {
            return true;
        }
        return ownerFqName.startsWith("java.util.")
                && isPureUtilFactoryMethod(ownerFqName.substring("java.util.".length()), methodName);
    }

    static boolean isPureStaticFactoryCall(MethodInvocationTree mi) {
        if (!(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var m = ms.getIdentifier().toString();
        if (ALWAYS_PURE_METHODS.contains(m)) {
            return true;
        }
        var owner = AstTrees.simpleReceiverName(ms.getExpression());
        if (owner == null) {
            return false;
        }
        if (isPureUtilFactoryMethod(owner, m)) {
            return true;
        }
        return owner.equals("String")
                && (m.equals("valueOf") || m.equals("format") || m.equals("copyValueOf") || m.equals("join"));
    }

    private static boolean isPureUtilFactoryMethod(String simpleName, String methodName) {
        return switch (simpleName) {
            case "Collections" ->
                PURE_COLLECTIONS_METHODS.contains(methodName) || methodName.startsWith("unmodifiable");
            case "List", "Set", "Map" -> PURE_COLLECTION_FACTORY_METHODS.contains(methodName);
            case "Optional", "OptionalInt", "OptionalLong", "OptionalDouble" ->
                PURE_OPTIONAL_METHODS.contains(methodName);
            case "Objects" -> PURE_OBJECTS_METHODS.contains(methodName);
            default -> false;
        };
    }

    static boolean isPureLocalNewClass(NewClassTree nc) {
        if (nc.getClassBody() != null) {
            return false;
        }
        Tree id = nc.getIdentifier();
        if (id instanceof ParameterizedTypeTree ptt) {
            id = ptt.getType();
        }
        return PURE_LOCAL_TYPES.contains(SymbolKeys.simpleTreeName(id));
    }

    static boolean isPureLocalInitializer(ExpressionTree expr) {
        return switch (expr) {
            case ParenthesizedTree pt -> isPureLocalInitializer(pt.getExpression());
            case LiteralTree ignored -> true;
            case BinaryTree ignored -> true;
            case UnaryTree ignored -> true;
            case NewArrayTree ignored -> true;
            case NewClassTree nc -> isPureLocalNewClass(nc);
            case MethodInvocationTree mi -> isPureStaticFactoryCall(mi);
            default -> false;
        };
    }

    static boolean isNonReportingMutationMethod(String methodName) {
        return NON_REPORTING_MUTATION_METHODS.contains(methodName.toLowerCase(Locale.ROOT));
    }

    static boolean isErrorReportingMethodName(String methodName) {
        var m = methodName.toLowerCase(Locale.ROOT);
        if (m.equals("notify") || m.equals("notifyall")) {
            return false;
        }
        return startsWithAny(m, ERROR_REPORTING_METHOD_PREFIXES) || containsAny(m, ERROR_REPORTING_METHOD_SUBSTRINGS);
    }

    static boolean isErrorReportingCollaborator(String name) {
        return containsAny(name.toLowerCase(Locale.ROOT), ERROR_REPORTING_COLLABORATOR_SUBSTRINGS);
    }

    private static boolean startsWithAny(String value, List<String> prefixes) {
        for (var prefix : prefixes) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String value, List<String> substrings) {
        for (var sub : substrings) {
            if (value.contains(sub)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLoggerName(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith("log") || lower.endsWith("logger") || lower.endsWith("logging");
    }

    static boolean isExceptionRef(TreePath exprPath, BiPredicate<TreePath, IdentifierTree> identMatcher) {
        var cur = AstTrees.unwrapParensPath(exprPath);
        return switch (cur.getLeaf()) {
            case IdentifierTree id -> identMatcher.test(cur, id);
            case MethodInvocationTree mi
            when mi.getArguments().isEmpty()
                    && mi.getMethodSelect() instanceof MemberSelectTree ms
                    && ms.getIdentifier().contentEquals("getCause") ->
                isExceptionRef(new TreePath(new TreePath(cur, ms), ms.getExpression()), identMatcher);
            default -> false;
        };
    }

    static boolean argsReferenceIdent(
            List<? extends ExpressionTree> args,
            TreePath callPath,
            BiPredicate<TreePath, IdentifierTree> identMatcher) {
        for (var arg : args) {
            if (referencesIdent(new TreePath(callPath, arg), identMatcher)) {
                return true;
            }
        }
        return false;
    }

    static boolean referencesIdent(TreePath rootPath, BiPredicate<TreePath, IdentifierTree> identMatcher) {
        return new PathPredicateScanner() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                return identMatcher.test(getCurrentPath(), node) ? markFound() : null;
            }
        }.matches(rootPath);
    }

    static boolean passesExceptionObjectToCall(TreePath exprPath, BiPredicate<TreePath, IdentifierTree> identMatcher) {
        return new PathPredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var miPath = getCurrentPath();
                for (var arg : node.getArguments()) {
                    if (isExceptionRef(new TreePath(miPath, arg), identMatcher)) {
                        return markFound();
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(exprPath);
    }

    static boolean containsInitCause(TreePath blockPath, BiPredicate<TreePath, IdentifierTree> identMatcher) {
        return new PathPredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && ms.getIdentifier().contentEquals("initCause")
                        && node.getArguments().size() == 1
                        && node.getArguments().get(0) instanceof IdentifierTree id
                        && identMatcher.test(new TreePath(getCurrentPath(), id), id)) {
                    return markFound();
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(blockPath);
    }

    private abstract static class PathPredicateScanner extends TreePathScanner<Void, Void> {
        private boolean found;

        final Void markFound() {
            found = true;
            return null;
        }

        @Override
        public final Void scan(Tree tree, Void p) {
            return found ? null : super.scan(tree, p);
        }

        final boolean matches(TreePath root) {
            AstTrees.scan(this, root);
            return found;
        }
    }
}
