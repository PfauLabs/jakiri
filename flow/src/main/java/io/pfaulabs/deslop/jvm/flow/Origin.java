package io.pfaulabs.deslop.jvm.flow;

/**
 * Where an object comes from.
 *
 * @param what the type of a new object, the key of a field or method, or the number of a parameter
 * @param method the key of the method that has the instruction
 * @param at the index of the instruction, or {@link Instruction#NONE} for a parameter
 */
public record Origin(Kind kind, String what, String method, int at) implements Comparable<Origin> {
    /** The kinds of places that objects come from. */
    public enum Kind {
        /** Created here. */
        NEW,
        /** Given by the caller. */
        PARAMETER,
        /** Taken from a field. */
        FIELD,
        /** Returned by a method that says nothing about it. */
        CALL,
        /** Created by a library as a collection that rejects changes. */
        IMMUTABLE,
        /** Created by a library as an empty collection that rejects only additions. */
        IMMUTABLE_EMPTY,
        /** Anything. */
        UNKNOWN
    }

    @Override
    public int compareTo(Origin other) {
        var byKind = kind.compareTo(other.kind);
        if (byKind != 0) {
            return byKind;
        }
        var byWhat = what.compareTo(other.what);
        if (byWhat != 0) {
            return byWhat;
        }
        var byMethod = method.compareTo(other.method);
        return byMethod != 0 ? byMethod : Integer.compare(at, other.at);
    }
}
