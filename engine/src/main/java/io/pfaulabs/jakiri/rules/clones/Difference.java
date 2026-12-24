package io.pfaulabs.jakiri.rules.clones;

import java.util.List;
import lombok.RequiredArgsConstructor;

/**
 * A place where two pieces of code differ.
 *
 * @param a the node in the first piece, or {@link #NONE}
 * @param b the node in the second piece, or {@link #NONE}
 */
record Difference(Need need, int a, int b) {
    static final int NONE = -1;

    /** What a method for both pieces would take in this place. */
    @RequiredArgsConstructor
    enum Need {
        /** A value that the caller has at hand. */
        VALUE(1),
        /** Nothing, if the method is in a common superclass: each class has a member of this name. */
        OWN_MEMBER(2),
        /** The same for a field that the code changes, which has to move there too. */
        OWN_STATE(2),
        /** An interface that both types can have, since each has a method of this name. */
        LIKE_MEMBER(2),
        /** A type parameter. */
        TYPE(3),
        /** A function, for another call, operator or computed value. */
        FUNCTION(4),
        /** A flag, for a step that only one piece has. */
        STEP(5),
        /** Nothing that a parameter can carry. */
        IMPOSSIBLE(1000);

        final int cost;
    }

    /** How much the differences take away from what sharing the code brings. */
    static int cost(List<Difference> differences) {
        return differences.stream().mapToInt(d -> d.need.cost).sum();
    }
}
