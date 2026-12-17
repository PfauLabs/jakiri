package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
            "java.io.EOFException",
            "java.io.UTFDataFormatException",
            "java.io.FileNotFoundException",
            "java.lang.ClassNotFoundException",
            "java.lang.NoSuchMethodException",
            "java.lang.NoSuchFieldException"
    );

    private static final Set<String> GENERIC_EXCEPTIONS = Set.of(
            "java.lang.Throwable",
            "java.lang.Exception",
            "java.lang.RuntimeException",
            "java.lang.Error",
            "java.lang.InterruptedException"
    );

    private static final Set<String> CLEANUP_MEMBER_METHODS = Set.of(
            "close", "shutdown", "shutdownnow", "destroy", "disconnect",
            "stop", "cancel", "release", "delete", "evict", "invalidate", "flush"
    );

    private static final Set<String> NON_REPORTING_MUTATION_METHODS = Set.of(
            "close", "closequietly", "cleanup", "shutdown", "shutdownnow", "destroy", "disconnect",
            "stop", "cancel", "release", "dispose", "unlock", "lock",
            "delete", "deleteifexists", "deletequietly", "deletedirectory", "flush",
            "clear", "reset", "evict", "evictall", "invalidate", "invalidateall",
            "remove", "removeall", "removeif", "retainall",
            "drain", "purge", "rewind", "flip", "compact", "trim", "trimtosize",
            "put", "putall", "putifabsent", "add", "addall", "set",
            "get", "getordefault", "contains", "containskey", "containsvalue", "size", "isempty",
            "offer", "poll", "peek", "pop", "push", "replace", "replaceall", "merge",
            "compute", "computeifabsent", "computeifpresent"
    );

    private static final Set<String> FLUENT_LOG_METHODS = Set.of(
            "atinfo", "atwarn", "aterror", "atdebug", "attrace"
    );

    private static final Set<String> ALWAYS_PURE_METHODS = Set.of(
            "toString", "hashCode", "equals", "getClass",
            "getMessage", "getLocalizedMessage", "getCause", "getStackTrace", "getSuppressed"
    );

    private static final Set<String> PURE_LOCAL_TYPES = Set.of(
            "String", "StringBuilder", "StringBuffer",
            "ArrayList", "LinkedList", "HashSet", "LinkedHashSet", "TreeSet", "ArrayDeque",
            "HashMap", "LinkedHashMap", "TreeMap", "EnumMap", "EnumSet", "BitSet"
    );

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
            "java.lang.Character"
    );

    private static final Set<String> PURE_COLLECTION_FACTORY_METHODS = Set.of(
            "of", "copyOf", "ofEntries", "entry"
    );

    private static final Set<String> PURE_COLLECTIONS_METHODS = Set.of(
            "emptyList", "emptySet", "emptyMap", "emptyIterator", "emptyListIterator",
            "emptyEnumeration", "emptyNavigableMap", "emptyNavigableSet",
            "emptySortedMap", "emptySortedSet",
            "singleton", "singletonList", "singletonMap", "nCopies"
    );

    private static final Set<String> PURE_OPTIONAL_METHODS = Set.of(
            "empty", "of", "ofNullable", "isPresent", "isEmpty", "get", "orElse"
    );

    private static final Set<String> PURE_OBJECTS_METHODS = Set.of(
            "toString", "equals", "deepEquals", "hash", "hashCode",
            "isNull", "nonNull", "requireNonNullElse", "requireNonNullElseGet"
    );


    static boolean receiverEndsWith(ExpressionTree recv, String suffix) {
        if (recv instanceof IdentifierTree id) {
            return id.getName().toString().endsWith(suffix);
        }
        if (recv instanceof MemberSelectTree ms) {
            return ms.getIdentifier().toString().endsWith(suffix);
        }
        return false;
    }

    static void collectStringLiterals(ExpressionTree expr, List<String> out) {
        if (expr == null) return;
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
        if (expr == null) return false;
        if (expr instanceof ParenthesizedTree pt) {
            return isExceptionMessageExpr(pt.getExpression(), catchVar, messageVars);
        }
        if (expr instanceof IdentifierTree id) {
            return messageVars.contains(id.getName().toString());
        }
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var m = ms.getIdentifier().toString();
            var recv = ms.getExpression();
            if ((m.equals("getMessage") || m.equals("getLocalizedMessage") || m.equals("toString"))
                    && mi.getArguments().isEmpty()
                    && isExceptionRef(recv, catchVar)) {
                return true;
            }
            if ((m.equals("toLowerCase") || m.equals("toUpperCase") || m.equals("trim") || m.equals("strip"))
                    && isExceptionMessageExpr(recv, catchVar, messageVars)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExceptionRef(ExpressionTree expr, String varName) {
        return isExceptionRef(expr, Set.of(varName));
    }

    static boolean isExceptionRef(ExpressionTree expr, Set<String> vars) {
        if (expr instanceof ParenthesizedTree pt) return isExceptionRef(pt.getExpression(), vars);
        if (expr instanceof IdentifierTree id && vars.contains(id.getName().toString())) return true;
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                && ms.getIdentifier().contentEquals("getCause") && mi.getArguments().isEmpty()) {
            return isExceptionRef(ms.getExpression(), vars);
        }
        return false;
    }

    static boolean isCaseFolded(ExpressionTree expr, Set<String> caseFoldedVars) {
        if (expr instanceof ParenthesizedTree pt) return isCaseFolded(pt.getExpression(), caseFoldedVars);
        if (expr instanceof IdentifierTree id) return caseFoldedVars.contains(id.getName().toString());
        if (expr instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms) {
            var m = ms.getIdentifier().toString();
            return m.equals("toLowerCase") || m.equals("toUpperCase")
                    || isCaseFolded(ms.getExpression(), caseFoldedVars);
        }
        return false;
    }

    static boolean isInBranchingOrCondition(TreePath path) {
        for (var p = path.getParentPath(); p != null; p = p.getParentPath()) {
            var leaf = p.getLeaf();
            if (leaf instanceof IfTree || leaf instanceof ConditionalExpressionTree
                    || leaf instanceof WhileLoopTree || leaf instanceof DoWhileLoopTree
                    || leaf instanceof ReturnTree || leaf instanceof VariableTree) {
                return true;
            }
            if (leaf instanceof ExpressionStatementTree || leaf instanceof BlockTree) {
                return false;
            }
        }
        return false;
    }

    static boolean isCleanupOrLifecycleMethodName(String lowerName) {
        return lowerName.equals("stop")
                || lowerName.equals("main")
                || lowerName.equals("onapplicationevent")
                || lowerName.equals("onshutdown")
                || lowerName.startsWith("close")
                || lowerName.startsWith("cleanup")
                || lowerName.startsWith("shutdown")
                || lowerName.startsWith("destroy")
                || lowerName.startsWith("delete")
                || lowerName.startsWith("release")
                || lowerName.startsWith("flush")
                || lowerName.startsWith("evict")
                || lowerName.startsWith("invalidate");
    }

    static boolean hasBoundaryMethodAnnotation(MethodTree mt) {
        if (mt.getModifiers() == null) {
            return false;
        }
        for (var a : mt.getModifiers().getAnnotations()) {
            var an = SymbolKeys.simpleTreeName(a.getAnnotationType());
            if (an.equals("PreDestroy") || an.equals("Scheduled") || an.equals("EventListener")
                    || an.equals("AsyncEventListener") || an.equals("StartupEvent")) {
                return true;
            }
        }
        return false;
    }

    static boolean containsCleanupCall(BlockTree block) {
        return new TreePredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                var sel = node.getMethodSelect();
                if (sel instanceof MemberSelectTree ms) {
                    var lower = ms.getIdentifier().toString().toLowerCase(Locale.ROOT);
                    if (CLEANUP_MEMBER_METHODS.contains(lower) || isDeleteMethodName(lower)) {
                        return markFound();
                    }
                } else if (sel instanceof IdentifierTree id
                        && isDeleteMethodName(id.getName().toString().toLowerCase(Locale.ROOT))) {
                    return markFound();
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(block);
    }

    private static boolean isDeleteMethodName(String lower) {
        return lower.endsWith("deleteifexists")
                || lower.endsWith("deletequietly")
                || lower.endsWith("deletedirectory");
    }

    static boolean containsInitCause(BlockTree block, String varName) {
        return new TreePredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && ms.getIdentifier().contentEquals("initCause")
                        && node.getArguments().size() == 1
                        && node.getArguments().get(0) instanceof IdentifierTree id
                        && id.getName().contentEquals(varName)) {
                    return markFound();
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(block);
    }

    static boolean referencesIdent(Tree tree, String varName) {
        return referencesAnyIdent(tree, Set.of(varName));
    }

    static boolean isParseProbeContext(TreePath catchPath, List<String> caughtTypes, boolean returnsFallback) {
        if (!returnsFallback) return false;
        var benignType = !caughtTypes.isEmpty() && caughtTypes.stream().allMatch(BENIGN_PROBE_EXCEPTIONS::contains);
        var specificNonGeneric = !caughtTypes.isEmpty() && caughtTypes.stream().noneMatch(GENERIC_EXCEPTIONS::contains);
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                var name = mt.getName().toString().toLowerCase(Locale.ROOT);
                if (name.startsWith("try") && specificNonGeneric) {
                    return true;
                }
                if (name.startsWith("is") || name.startsWith("can")
                        || name.contains("parse") || name.contains("ornull") || name.contains("optional")) {
                    return benignType;
                }
                break;
            }
        }
        return benignType && caughtTypes.stream().noneMatch(t -> t.equals("java.lang.IllegalArgumentException"));
    }

    static boolean referencesAnyIdent(Tree tree, Set<String> names) {
        return new TreePredicateScanner() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void p) {
                return names.contains(node.getName().toString()) ? markFound() : null;
            }
        }.matches(tree);
    }

    static boolean argsUseExceptionText(List<? extends ExpressionTree> args, String varName) {
        return argsReferenceAny(args, Set.of(varName));
    }

    static boolean argsReferenceAny(List<? extends ExpressionTree> args, Set<String> names) {
        if (names.isEmpty()) {
            return false;
        }
        for (var arg : args) {
            if (referencesAnyIdent(arg, names)) {
                return true;
            }
        }
        return false;
    }

    static boolean isFallbackReturn(ExpressionTree expr) {
        if (expr == null || expr.getKind() == Tree.Kind.NULL_LITERAL) {
            return true;
        }
        if (expr instanceof ParenthesizedTree pt) {
            return isFallbackReturn(pt.getExpression());
        }
        if (expr instanceof LiteralTree lt) {
            var v = lt.getValue();
            return Boolean.FALSE.equals(v) || Integer.valueOf(0).equals(v)
                    || Long.valueOf(0L).equals(v) || "".equals(v);
        }
        return isEmptyCollectionOrOptionalFactory(expr) || MethodBodyAnalyzer.isTrivialStubReturn(expr);
    }

    static boolean isCompletedFutureOrStageCallAst(MethodInvocationTree mi) {
        if (!(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var method = ms.getIdentifier().toString();
        if (!method.equals("completedFuture") && !method.equals("completedStage")) {
            return false;
        }
        return "CompletableFuture".equals(immediateReceiverName(ms.getExpression()));
    }

    private static boolean isEmptyCollectionOrOptionalFactory(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !mi.getArguments().isEmpty()
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        var owner = immediateReceiverName(ms.getExpression());
        if (owner == null) {
            return false;
        }
        var m = ms.getIdentifier().toString();
        return (m.equals("of") && (owner.equals("List") || owner.equals("Set") || owner.equals("Map")))
                || (m.equals("empty") && (owner.equals("Optional") || owner.equals("OptionalInt")
                || owner.equals("OptionalLong") || owner.equals("OptionalDouble")))
                || (owner.equals("Collections")
                && (m.equals("emptyList") || m.equals("emptyMap") || m.equals("emptySet")));
    }

    static boolean restoresInterruptInEnclosingMethod(TreePath catchPath, BlockTree catchBlock) {
        // Recognizes the uninterruptible-loop idiom: catch records `interrupted = true` / `wasInterrupted.set(true)`
        // and the enclosing method restores `Thread.currentThread().interrupt()` in finally / after the loop.
        if (!mentionsInterrupt(catchBlock)) {
            return false;
        }
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt && mt.getBody() != null) {
                return containsThreadInterrupt(mt.getBody());
            }
        }
        return false;
    }

    private static boolean mentionsInterrupt(BlockTree block) {
        return new TreePredicateScanner() {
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
        for (var p = catchPath.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof MethodTree mt) {
                return mt.getName().contentEquals("clone");
            }
        }
        return false;
    }

    static boolean isConsolePrintCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)) {
            return false;
        }
        if (ms.getIdentifier().toString().equalsIgnoreCase("printStackTrace")) {
            return true;
        }
        ExpressionTree cur = ms.getExpression();
        while (true) {
            if (cur instanceof MemberSelectTree inner) {
                if (inner.getExpression() instanceof IdentifierTree id) {
                    if (id.getName().toString().equalsIgnoreCase("System")) {
                        var field = inner.getIdentifier().toString();
                        return field.equalsIgnoreCase("err") || field.equalsIgnoreCase("out");
                    }
                    return false;
                }
                cur = inner.getExpression();
            } else if (cur instanceof MethodInvocationTree innerCall) {
                cur = innerCall.getMethodSelect();
            } else {
                return false;
            }
        }
    }

    static boolean isStructuredLogCall(ExpressionTree expr) {
        if (!(expr instanceof MethodInvocationTree mi)) return false;
        ExpressionTree cur = mi.getMethodSelect();
        while (cur != null) {
            if (cur instanceof MemberSelectTree ms) {
                var recv = ms.getExpression();
                if (recv instanceof IdentifierTree id && isLoggerName(id.getName().toString())) {
                    return true;
                }
                if (recv instanceof MemberSelectTree recvMs && isLoggerName(recvMs.getIdentifier().toString())) {
                    return true;
                }
                cur = recv;
            } else if (cur instanceof MethodInvocationTree innerCall) {
                var sel = innerCall.getMethodSelect();
                var m = switch (sel) {
                    case MemberSelectTree innerMs -> innerMs.getIdentifier().toString().toLowerCase(Locale.ROOT);
                    case IdentifierTree innerId -> innerId.getName().toString().toLowerCase(Locale.ROOT);
                    default -> "";
                };
                if (FLUENT_LOG_METHODS.contains(m) || m.equals("getlogger") || m.equals("getlog")) {
                    return true;
                }
                cur = sel;
            } else {
                break;
            }
        }
        return false;
    }

    static boolean passesExceptionObjectToCall(ExpressionTree expr, Set<String> causeVars) {
        return new TreePredicateScanner() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                for (var arg : node.getArguments()) {
                    if (isExceptionRef(arg, causeVars)) {
                        return markFound();
                    }
                }
                return super.visitMethodInvocation(node, p);
            }
        }.matches(expr);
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
        return new TreePredicateScanner() {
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
        var recv = ms.getExpression();
        var owner = switch (recv) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree recvMs -> recvMs.getIdentifier().toString();
            default -> "";
        };
        if (isPureUtilFactoryMethod(owner, m)) {
            return true;
        }
        return owner.equals("String")
                && (m.equals("valueOf") || m.equals("format") || m.equals("copyValueOf") || m.equals("join"));
    }

    private static boolean isPureUtilFactoryMethod(String simpleName, String methodName) {
        return switch (simpleName) {
            case "Collections" -> PURE_COLLECTIONS_METHODS.contains(methodName)
                    || methodName.startsWith("unmodifiable");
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
        if (expr == null) {
            return true;
        }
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
        return m.startsWith("report")
                || m.startsWith("send")
                || m.startsWith("reply")
                || m.startsWith("respond")
                || m.startsWith("notify")
                || m.startsWith("alert")
                || m.startsWith("warn")
                || m.startsWith("fail")
                || m.startsWith("reject")
                || m.startsWith("abort")
                || m.startsWith("deny")
                || m.startsWith("nack")
                || m.startsWith("broadcast")
                || m.startsWith("tell")
                || m.startsWith("emit")
                || m.startsWith("publish")
                || m.startsWith("record")
                || m.startsWith("log")
                || m.startsWith("observe")
                || m.startsWith("audit")
                || m.startsWith("track")
                || m.startsWith("capture")
                || m.contains("error")
                || m.contains("fail")
                || m.contains("exception")
                || m.contains("notfound")
                || m.contains("badrequest")
                || m.contains("unauthorized")
                || m.contains("forbidden")
                || m.contains("unavailable")
                || m.contains("timeout")
                || m.contains("invalid")
                || m.contains("missing")
                || m.contains("warning")
                || m.contains("problem")
                || m.contains("violation")
                || m.contains("diagnostic")
                || m.contains("message")
                || m.contains("feedback");
    }

    static boolean isErrorReportingCollaborator(String name) {
        var n = name.toLowerCase(Locale.ROOT);
        return n.contains("report")
                || n.contains("error")
                || n.contains("fail")
                || n.contains("exception")
                || n.contains("alert")
                || n.contains("notif")
                || n.contains("reply")
                || n.contains("replies")
                || n.contains("respond")
                || n.contains("response")
                || n.contains("sender")
                || n.contains("audience")
                || n.contains("messenger")
                || n.contains("callback")
                || n.contains("observer")
                || n.contains("listener")
                || n.contains("metric")
                || n.contains("telemetry")
                || n.contains("monitor")
                || n.contains("audit")
                || n.contains("tracer")
                || n.contains("diagnostic")
                || n.contains("problem")
                || n.contains("violation")
                || n.contains("feedback")
                || n.contains("http")
                || n.contains("servlet")
                || n.contains("exchange");
    }

    static String immediateReceiverName(ExpressionTree expr) {
        while (expr instanceof ParenthesizedTree pt) {
            expr = pt.getExpression();
        }
        return switch (expr) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> null;
        };
    }

    private static boolean isLoggerName(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith("log") || lower.endsWith("logger");
    }
}
