package io.pfaulabs.jakiri.semantic;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The code of a method as a tree with resolved symbols, for rules that compare methods with each other.
 *
 * @param nodes the tree in preorder; the first node is the method, its children are the parameters and the body
 * @param externalTypeOrigins the artifact of each library type that the code uses
 */
public record CodeFact(Header header, List<Node> nodes, Map<String, String> externalTypeOrigins) {
    /** The value of {@link Node#local} for everything but parameters and local variables. */
    public static final int NO_LOCAL = -1;

    /**
     * What the declaration of the method says besides its types.
     *
     * @param lock {@code this} or the class whose lock a {@code synchronized} method takes, or an empty string
     */
    public record Header(String typeBounds, String lock, String thrown, boolean isVarArgs) {}

    public CodeFact {
        nodes = List.copyOf(nodes);
        externalTypeOrigins = externalTypeOrigins.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new TreeMap<>(externalTypeOrigins));
    }

    /**
     * One statement or expression. Parentheses are left out, an instance member always has its {@code this}, and the
     * statement of a branch or loop is always in a block, so code that differs only in them has the same tree.
     *
     * @param kind the name of the javac tree kind, or {@code PARAMETER} or {@code TYPE}
     * @param label what tells nodes of a kind apart: the resolved symbol, the value of a literal, the name of a local
     * @param type the type of an expression or a declared variable, with the type variables of the method by position
     * @param local the number of the local variable that the node declares or names, in the order of appearance
     * @param size how many nodes the subtree has, this one included
     */
    public record Node(String kind, String label, String type, int local, int size, int line, int endLine) {}
}
