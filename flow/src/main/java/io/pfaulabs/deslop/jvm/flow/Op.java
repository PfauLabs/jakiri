package io.pfaulabs.deslop.jvm.flow;

/** What an {@link Instruction} does. {@code a}, {@code b} are its arguments and {@code to} the register it writes. */
public enum Op {
    /** {@code to} = the literal {@code symbol} of the type {@code type}; the symbol of null is {@code null}. */
    CONSTANT,
    /** {@code to = a}. */
    MOVE,
    /** {@code to} = a value that the front end does not describe. */
    UNKNOWN,
    /** {@code to = a.symbol}, or the static field {@code symbol} without an argument. */
    GET_FIELD,
    /** {@code a.symbol = b}, or {@code symbol = a} for a static field. */
    SET_FIELD,
    /** {@code to = a[b]}. */
    GET_ELEMENT,
    /** {@code a[b] = c}. */
    SET_ELEMENT,
    /** {@code to = a.length}. */
    LENGTH,
    /** {@code to = new type(args)}, where {@code symbol} is the constructor. */
    NEW,
    /** {@code to = new type[args]}; {@code detail} is the number of elements that an initializer lists. */
    NEW_ARRAY,
    /** {@code to = a.symbol(b...)}, where the receiver decides which override runs; {@code detail} is its type. */
    CALL,
    /** Like {@link #CALL}, but exactly {@code symbol} runs: {@code super.m()}, {@code this(...)}. */
    CALL_EXACT,
    /** {@code to = symbol(args)}. */
    CALL_STATIC,
    /** {@code to} = the function {@code symbol}, a method with {@link Method#captured} registers for the arguments. */
    LAMBDA,
    /** {@code to} = a reference to the method {@code symbol}, bound to the object {@code a} if there is one. */
    METHOD_REFERENCE,
    /** {@code to = symbol a}: {@code -}, {@code ~}, {@code !}. */
    UNARY,
    /** {@code to = a symbol b}; {@code detail} is the type in which the operands are compared or computed. */
    BINARY,
    /** {@code to = a instanceof type}. */
    IS_INSTANCE,
    /** {@code to = (type) a}. */
    CAST,
    /** Goes on at {@code target}. */
    JUMP,
    /** Goes on at {@code target} if {@code a} is true and at the next instruction if it is not. */
    JUMP_IF,
    /** Leaves the method, with the value {@code a} if there is one. */
    RETURN,
    /** Throws {@code a} of the static type {@code type}. */
    THROW,
    /** The start of a handler: {@code to} = the exception caught. */
    CATCH,
    /** Takes the lock of {@code a}. */
    LOCK,
    /** Releases the lock of {@code a}. */
    UNLOCK
}
