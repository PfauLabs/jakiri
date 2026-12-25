package io.pfaulabs.deslop.jvm.flow;

import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Which methods do nothing but compute their result, and which collections in fields each method changes. */
public final class Effects {
    /** Everything in these packages and classes only computes. */
    private static final List<String> PURE_LIBRARY = List.of(
            "java.lang.String#",
            "java.lang.Math#",
            "java.lang.Integer#",
            "java.lang.Long#",
            "java.lang.Double#",
            "java.lang.Boolean#",
            "java.lang.Character#",
            "java.lang.Enum#",
            "java.lang.Object#<init>",
            "java.lang.Object#getClass",
            "java.lang.Object#equals",
            "java.lang.Object#hashCode",
            "java.lang.Object#toString",
            "java.lang.Record#",
            "java.math.",
            "java.time.",
            "java.util.Objects#equals",
            "java.util.Objects#hash",
            "java.util.Optional#of",
            "java.util.Optional#empty",
            "java.util.Optional#isPresent",
            "java.util.Optional#isEmpty",
            "java.util.Optional#orElse(",
            "java.util.UUID#");

    private static final Set<String> PURE_COLLECTION_METHODS = Set.of(
            "of",
            "copyOf",
            "entry",
            "size",
            "isEmpty",
            "contains",
            "containsKey",
            "containsValue",
            "get",
            "getOrDefault",
            "getFirst",
            "getLast",
            "indexOf",
            "iterator",
            "hasNext",
            "keySet",
            "values",
            "entrySet",
            "getKey",
            "getValue",
            "emptyList",
            "emptyMap",
            "emptySet",
            "singletonList",
            "singleton",
            "unmodifiableList",
            "unmodifiableMap",
            "unmodifiableSet",
            "subList");

    private static final Set<String> COLLECTION_CHANGES = Set.of(
            "add",
            "addAll",
            "addFirst",
            "addLast",
            "clear",
            "offer",
            "poll",
            "pollFirst",
            "pollLast",
            "pop",
            "push",
            "put",
            "putAll",
            "putIfAbsent",
            "remove",
            "removeAll",
            "removeFirst",
            "removeIf",
            "removeLast",
            "retainAll");

    private static final int MAX_ROUNDS = 12;

    private final FlowProgram program;
    private final Functions functions;
    private final Map<String, Boolean> isPure = new HashMap<>();
    private final Map<String, Set<String>> changedFields = new HashMap<>();

    public Effects(FlowProgram program, Functions functions) {
        this.program = program;
        this.functions = functions;
        findPure();
        findChanges();
    }

    /** Whether a call of the method is worth nothing if its result is not used. */
    public boolean isPure(Method method) {
        return isPure.getOrDefault(method.key(), false);
    }

    /** The fields of {@code this} with collections that the method adds to or removes from, itself or through others. */
    public Set<String> changedFields(Method method) {
        return changedFields.getOrDefault(method.key(), Set.of());
    }

    // --- methods that only compute

    /** Starts from the belief that every method is pure and gives it up until nothing speaks against the rest. */
    private void findPure() {
        program.methods().forEach(m -> isPure.put(m.key(), !m.code().isEmpty()));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var method : program.methods()) {
                if (isPure(method) && !onlyComputes(method)) {
                    isPure.put(method.key(), false);
                    isChanged = true;
                }
            }
        }
    }

    private boolean onlyComputes(Method method) {
        if (!method.lock().isEmpty()) {
            return false;
        }
        for (var i : method.code()) {
            var isFine = switch (i.op()) {
                // Checks its arguments, which a caller may be after.
                case THROW, LOCK, UNLOCK -> false;
                case SET_FIELD -> method.isConstructor() && isOnThis(method, i, 2);
                case SET_ELEMENT -> isNew(method, i.arg(0));
                case CALL, CALL_EXACT, CALL_STATIC, NEW -> isPureCall(method, i);
                default -> true;
            };
            if (!isFine) {
                return false;
            }
        }
        return true;
    }

    private boolean isNew(Method method, int register) {
        var origins = functions.origins(method, register);
        return !origins.isEmpty() && origins.stream().allMatch(i -> i.op() == Op.NEW || i.op() == Op.NEW_ARRAY);
    }

    private boolean isPureCall(Method method, Instruction call) {
        if (program.targets(call).isEmpty()) {
            return isPureLibraryCall(method, call);
        }
        var targets = program.allTargets(call);
        return !targets.isEmpty() && targets.stream().allMatch(this::isPure);
    }

    private boolean isPureLibraryCall(Method method, Instruction call) {
        var key = call.symbol();
        if (PURE_LIBRARY.stream().anyMatch(key::startsWith)) {
            return true;
        }
        if (!key.startsWith("java.util.")) {
            return false;
        }
        var name = call.name();
        // A list that the method has made itself is a part of the result.
        return call.op() == Op.NEW
                || PURE_COLLECTION_METHODS.contains(name)
                || (COLLECTION_CHANGES.contains(name) && !call.args().isEmpty() && isNew(method, call.arg(0)));
    }

    // --- collections that change

    private void findChanges() {
        for (var round = 0; round < MAX_ROUNDS; round++) {
            var isChanged = false;
            for (var method : program.methods()) {
                if (method.hasReceiver() && !method.code().isEmpty()) {
                    var found = changesOf(method);
                    isChanged |= !found.equals(changedFields.put(method.key(), found)) && !found.isEmpty();
                }
            }
            if (!isChanged) {
                return;
            }
        }
    }

    private Set<String> changesOf(Method method) {
        var found = new TreeSet<String>();
        for (var i : method.code()) {
            if (!i.isCall() || i.args().isEmpty()) {
                continue;
            }
            if (isCollectionChange(i)) {
                for (var origin : functions.origins(method, i.arg(0))) {
                    if (origin.op() == Op.GET_FIELD && isOnThis(method, origin, 1)) {
                        found.add(origin.symbol());
                    }
                }
            } else if (i.op() != Op.CALL_STATIC
                    && i.arg(0) == method.parameters().get(0)) {
                program.allTargets(i).forEach(target -> found.addAll(changedFields(target)));
            }
        }
        return found;
    }

    /** Whether a call adds to or removes from the collection that it is made on. */
    public static boolean isCollectionChange(Instruction call) {
        return call.op() == Op.CALL
                && call.symbol().startsWith("java.util.")
                && !call.symbol().startsWith("java.util.concurrent.")
                && !call.symbol().startsWith("java.util.Iterator#")
                && !call.symbol().startsWith("java.util.ListIterator#")
                && COLLECTION_CHANGES.contains(call.name());
    }

    /** Whether the instruction reads or writes a field of the method's own object. */
    private static boolean isOnThis(Method method, Instruction i, int args) {
        return i.args().size() == args && i.arg(0) == method.parameters().get(0);
    }
}
