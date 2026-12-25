package io.pfaulabs.deslop.jvm.flow;

import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** What methods of the JDK return and do. */
@UtilityClass
final class Library {
    private static final Range SIZE = new Range(0, Integer.MAX_VALUE);
    private static final Range INDEX = new Range(-1, Integer.MAX_VALUE);

    private static final Map<String, Range> NUMBERS = Map.ofEntries(
            Map.entry("size()", SIZE),
            Map.entry("length()", SIZE),
            Map.entry("indexOf(java.lang.String)", INDEX),
            Map.entry("indexOf(int)", INDEX),
            Map.entry("indexOf(java.lang.Object)", INDEX),
            Map.entry("lastIndexOf(java.lang.String)", INDEX),
            Map.entry("lastIndexOf(int)", INDEX),
            Map.entry("lastIndexOf(java.lang.Object)", INDEX));

    private static final Set<String> COLLECTIONS =
            Set.of("java.util.List", "java.util.Set", "java.util.Map", "java.util.Collections");

    /** What a call returns, or null if nothing special is known about the method. */
    static @Nullable Value result(Instruction call, Method method, int index) {
        var hash = call.symbol().indexOf('#');
        if (hash < 0 || !call.symbol().startsWith("java.")) {
            return null;
        }
        var owner = call.symbol().substring(0, hash);
        var name = call.symbol().substring(hash + 1);
        var number = NUMBERS.get(name);
        if (number != null && owner.startsWith("java.")) {
            return Value.UNKNOWN.with(number);
        }
        var kind = immutable(call, owner, name);
        return kind == null
                ? null
                : Value.from(new Origin(kind, call.symbol(), method.key(), index))
                        .with(Value.Nullness.NOT_NULL);
    }

    private static Origin.@Nullable Kind immutable(Instruction call, String owner, String name) {
        if (name.equals("toList()") && owner.equals("java.util.stream.Stream")) {
            return Origin.Kind.IMMUTABLE;
        }
        if (call.op() != Op.CALL_STATIC || !COLLECTIONS.contains(owner)) {
            return null;
        }
        if (owner.equals("java.util.Collections")) {
            if (name.startsWith("unmodifiable") || name.startsWith("singleton")) {
                return Origin.Kind.IMMUTABLE;
            }
            return name.equals("emptyList()") || name.equals("emptySet()") || name.equals("emptyMap()")
                    ? Origin.Kind.IMMUTABLE_EMPTY
                    : null;
        }
        return name.startsWith("of(") || name.startsWith("copyOf(") || name.startsWith("ofEntries(")
                ? Origin.Kind.IMMUTABLE
                : null;
    }

    /** Whether another thread may change fields while the instruction runs, since it waits for a lock or a result. */
    static boolean waitsForOthers(Instruction i) {
        if (i.op() == Op.LOCK) {
            return true;
        }
        return i.isCall()
                && (i.symbol().startsWith("java.lang.Object#wait(")
                        || i.symbol().startsWith("java.lang.Thread#")
                        || (i.symbol().startsWith("java.util.concurrent.")
                                && !i.symbol().startsWith("java.util.concurrent.atomic.")
                                && !i.symbol().startsWith("java.util.concurrent.Concurrent")));
    }
}
