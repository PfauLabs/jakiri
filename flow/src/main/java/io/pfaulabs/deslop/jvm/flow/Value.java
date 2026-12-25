package io.pfaulabs.deslop.jvm.flow;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * What is known about a value at some point of a method.
 *
 * @param range the integers it may be, or null if it is something else
 * @param constants the literals and enum constants it may be, or null if it may be another one
 * @param not the literals and enum constants that it is not
 * @param types the types that it is known to have
 * @param notTypes the types that it is known not to have
 * @param origins where the object may come from, or an empty set if nothing is known
 */
public record Value(
        Nullness nullness,
        @Nullable Range range,
        @Nullable Set<String> constants,
        Set<String> not,
        Set<String> types,
        Set<String> notTypes,
        Set<Origin> origins) {
    /** Whether a reference is null. */
    public enum Nullness {
        NULL,
        NOT_NULL,
        /** Null on some ways to this point. */
        MAYBE_NULL,
        UNKNOWN
    }

    private static final int MAX_SET = 8;

    static final Value UNKNOWN = new Value(Nullness.UNKNOWN, null, null, Set.of(), Set.of(), Set.of(), Set.of());
    static final Value NOT_NULL = UNKNOWN.with(Nullness.NOT_NULL);
    static final Value NULL = UNKNOWN.with(Nullness.NULL).withConstants(Set.of());
    static final Value TRUE = UNKNOWN.with(Range.of(1));
    static final Value FALSE = UNKNOWN.with(Range.of(0));

    static Value ofType(String type) {
        var range = Range.ofType(type);
        return range == null ? UNKNOWN : UNKNOWN.with(range);
    }

    static Value of(boolean value) {
        return value ? TRUE : FALSE;
    }

    static Value of(Truth truth) {
        return truth == Truth.UNKNOWN ? UNKNOWN.with(Range.BOOLEAN) : of(truth == Truth.YES);
    }

    static Value from(Origin origin) {
        return new Value(Nullness.UNKNOWN, null, null, Set.of(), Set.of(), Set.of(), Set.of(origin));
    }

    static Value constant(String text) {
        return new Value(Nullness.NOT_NULL, null, Set.of(text), Set.of(), Set.of(), Set.of(), Set.of());
    }

    Value with(Nullness changed) {
        return changed == nullness ? this : new Value(changed, range, constants, not, types, notTypes, origins);
    }

    Value with(@Nullable Range changed) {
        return new Value(nullness, changed, constants, not, types, notTypes, origins);
    }

    Value withConstants(Set<String> changed) {
        return new Value(nullness, range, changed, not, types, notTypes, origins);
    }

    Value withoutConstant(String excluded) {
        return new Value(nullness, range, constants, plus(not, Set.of(excluded)), types, notTypes, origins);
    }

    Value withType(String type) {
        return new Value(Nullness.NOT_NULL, range, constants, not, plus(types, Set.of(type)), notTypes, origins);
    }

    Value withoutType(String type) {
        return new Value(nullness, range, constants, not, types, plus(notTypes, Set.of(type)), origins);
    }

    Value withOrigins(Set<Origin> changed) {
        return new Value(nullness, range, constants, not, types, notTypes, changed);
    }

    /** Whether a boolean is true. */
    public Truth truth() {
        return range == null || !range.isSingle() ? Truth.UNKNOWN : Truth.of(range.min() != 0);
    }

    /** What is true whichever of the two values it is. */
    Value join(Value other) {
        if (equals(other)) {
            return this;
        }
        return new Value(
                join(nullness, other.nullness),
                range == null || other.range == null ? null : range.join(other.range),
                constants == null || other.constants == null ? null : limited(plus(constants, other.constants)),
                common(not, other.not),
                common(types, other.types),
                common(notTypes, other.notTypes),
                joinOrigins(this, other));
    }

    private static Nullness join(Nullness a, Nullness b) {
        if (a == b) {
            return a;
        }
        var isNullSomewhere =
                a == Nullness.NULL || b == Nullness.NULL || a == Nullness.MAYBE_NULL || b == Nullness.MAYBE_NULL;
        return isNullSomewhere ? Nullness.MAYBE_NULL : Nullness.UNKNOWN;
    }

    private static @Nullable Set<String> limited(Set<String> set) {
        return set.size() > MAX_SET ? null : set;
    }

    private static Set<Origin> joinOrigins(Value a, Value b) {
        if (a.nullness == Nullness.NULL) {
            return b.origins;
        }
        if (b.nullness == Nullness.NULL) {
            return a.origins;
        }
        if (a.origins.isEmpty() || b.origins.isEmpty()) {
            return Set.of();
        }
        var all = plus(a.origins, b.origins);
        return all.size() > MAX_SET ? Set.of() : all;
    }

    private static <T extends Comparable<T>> Set<T> plus(Set<T> a, Set<T> b) {
        if (a.containsAll(b)) {
            return a;
        }
        var all = new TreeSet<>(a);
        all.addAll(b);
        return Collections.unmodifiableSet(all);
    }

    private static Set<String> common(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return Set.of();
        }
        if (a.equals(b)) {
            return a;
        }
        var both = new TreeSet<>(a);
        both.retainAll(b);
        return Collections.unmodifiableSet(both);
    }
}
