package io.pfaulabs.deslop.jvm.flow;

import io.pfaulabs.deslop.jvm.flow.Value.Nullness;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** The values that the registers of a method may hold, on every way through it. */
public final class Values {
    /** Is told about each instruction that can run, with what is known right before it. */
    @FunctionalInterface
    public interface Visitor {
        void visit(int index, Instruction instruction, State before);
    }

    private static final int WIDEN_AFTER = 3;
    private static final int MAX_VISITS = 40;
    private static final int MAX_INSTRUCTIONS = 6000;
    private static final int MAX_CHAIN = 4;

    private final FlowProgram program;
    private final Summaries summaries;
    private final Method method;
    private final Blocks blocks;
    private final @Nullable State[] entries;
    /** The only instruction that writes a register, or {@link Instruction#NONE} if there are several. */
    private final int[] writers;
    /** The registers that hold something in more than one block. */
    private final boolean[] isShared;

    private final boolean isTooLarge;

    Values(FlowProgram program, Summaries summaries, Method method) {
        this.program = program;
        this.summaries = summaries;
        this.method = method;
        this.blocks = new Blocks(method);
        this.entries = new State[blocks.size()];
        this.writers = new int[method.registers()];
        this.isShared = new boolean[method.registers()];
        this.isTooLarge = method.code().size() > MAX_INSTRUCTIONS;
        findWriters();
        if (!isTooLarge && !method.code().isEmpty()) {
            run();
        }
    }

    private void findWriters() {
        Arrays.fill(writers, Instruction.NONE);
        var isWritten = new boolean[method.registers()];
        var block = new int[method.registers()];
        for (var number = 0; number < blocks.size(); number++) {
            for (var i = blocks.get(number).from(); i < blocks.get(number).to(); i++) {
                var instruction = method.code().get(i);
                for (var arg : instruction.args()) {
                    isShared[arg] |= !isWritten[arg] || block[arg] != number;
                }
                var to = instruction.to();
                if (to != Instruction.NONE) {
                    writers[to] = isWritten[to] ? Instruction.NONE : i;
                    isShared[to] |= isWritten[to];
                    isWritten[to] = true;
                    block[to] = number;
                }
            }
        }
    }

    /** Whether the method is so long that nothing is known about it. */
    boolean isUnknown() {
        return isTooLarge;
    }

    /** Goes through the instructions that can run, block by block. */
    public void forEach(Visitor visitor) {
        for (var number = 0; number < blocks.size(); number++) {
            var entry = entries[number];
            if (entry != null) {
                var state = entry.copy();
                var block = blocks.get(number);
                for (var i = block.from(); i < block.to(); i++) {
                    visitor.visit(i, method.code().get(i), state);
                    if (!step(i, state)) {
                        break;
                    }
                }
            }
        }
    }

    private void run() {
        var start = new State(method.registers());
        for (var i = 0; i < method.parameters().size(); i++) {
            var isThis = i == 0 && method.hasReceiver();
            var origin = new Origin(Origin.Kind.PARAMETER, String.valueOf(i), method.key(), Instruction.NONE);
            var value = Value.from(origin).with(isThis ? Nullness.NOT_NULL : Nullness.UNKNOWN);
            start.set(
                    method.parameters().get(i),
                    value.with(Range.ofType(typeOf(method.parameters().get(i)))));
        }
        entries[0] = start;
        var visits = new int[blocks.size()];
        var pending = new TreeSet<Integer>();
        pending.add(0);
        while (!pending.isEmpty()) {
            var number = pending.first();
            pending.remove(number);
            var entry = entries[number];
            if (entry == null || visits[number]++ > MAX_VISITS) {
                continue;
            }
            var block = blocks.get(number);
            var state = entry.copy();
            for (var handler : block.handlers()) {
                flow(state, handler, visits, pending);
            }
            var isLeft = false;
            for (var i = block.from(); i < block.to() && !isLeft; i++) {
                var instruction = method.code().get(i);
                if (instruction.op() == Op.JUMP_IF) {
                    branch(instruction, i, state, visits, pending);
                    isLeft = true;
                } else {
                    isLeft = !step(i, state);
                    var to = instruction.to();
                    if (!isLeft && ((to != Instruction.NONE && isShared[to]) || instruction.op() == Op.SET_FIELD)) {
                        for (var handler : block.handlers()) {
                            flow(state, handler, visits, pending);
                        }
                    }
                }
            }
            if (!isLeft) {
                block.next().forEach(next -> flow(state, next, visits, pending));
            }
        }
    }

    private String typeOf(int register) {
        for (var local : method.locals()) {
            if (local.register() == register) {
                return local.type();
            }
        }
        return "";
    }

    private void branch(Instruction jump, int index, State state, int[] visits, SortedSet<Integer> pending) {
        var condition = state.get(jump.arg(0)).truth();
        if (condition != Truth.NO) {
            var taken = state.copy();
            if (assume(jump.arg(0), true, taken, 0)) {
                flow(taken, blocks.startingAt(jump.target()), visits, pending);
            }
        }
        if (condition != Truth.YES) {
            var other = state.copy();
            if (assume(jump.arg(0), false, other, 0)) {
                flow(other, blocks.startingAt(index + 1), visits, pending);
            }
        }
    }

    private void flow(State state, int to, int[] visits, SortedSet<Integer> pending) {
        var known = entries[to];
        if (known == null) {
            var entry = state.copy();
            for (var i = 0; i < isShared.length; i++) {
                if (!isShared[i]) {
                    entry.set(i, Value.UNKNOWN);
                }
            }
            entries[to] = entry;
            pending.add(to);
        } else {
            if (known.join(state, visits[to] > WIDEN_AFTER)) {
                pending.add(to);
            }
        }
    }

    // --- what a condition says

    /** Adds what follows from a boolean register being true or false, and says whether that is possible at all. */
    private boolean assume(int register, boolean isTrue, State state, int depth) {
        state.set(register, Value.of(isTrue));
        var writer = writers[register];
        if (writer == Instruction.NONE || depth > MAX_CHAIN) {
            return true;
        }
        var instruction = method.code().get(writer);
        return switch (instruction.op()) {
            case MOVE -> isStill(instruction.arg(0), writer) || assume(instruction.arg(0), isTrue, state, depth + 1);
            case BINARY -> assumeComparison(instruction, isTrue, state);
            case IS_INSTANCE -> {
                var value = state.get(instruction.arg(0));
                learn(
                        instruction.arg(0),
                        isTrue ? value.withType(instruction.type()) : value.withoutType(instruction.type()),
                        state);
                yield true;
            }
            case CALL, CALL_STATIC -> assumeCall(instruction, isTrue, state);
            default -> true;
        };
    }

    /** Whether nothing is known about the register from the instruction on, because it is written more than once. */
    private boolean isStill(int register, int since) {
        return writers[register] == Instruction.NONE && since >= 0;
    }

    private boolean assumeComparison(Instruction comparison, boolean isTrue, State state) {
        var operator = isTrue ? comparison.symbol() : negated(comparison.symbol());
        var a = comparison.arg(0);
        var b = comparison.arg(1);
        var left = state.get(a);
        var right = state.get(b);
        if (left.range() != null && right.range() != null) {
            var newLeft = left.range().where(operator, right.range());
            var newRight = right.range().where(swapped(operator), left.range());
            if (newLeft == null || newRight == null) {
                return false;
            }
            learn(a, left.with(newLeft), state);
            learn(b, right.with(newRight), state);
            return true;
        }
        return switch (operator) {
            case "==" -> assumeSame(a, b, state) && assumeSame(b, a, state);
            case "!=" -> {
                assumeOther(a, right, state);
                assumeOther(b, left, state);
                yield true;
            }
            default -> true;
        };
    }

    private boolean assumeSame(int register, int same, State state) {
        var value = state.get(register);
        var other = state.get(same);
        if (other.nullness() == Nullness.NULL) {
            if (value.nullness() == Nullness.NOT_NULL) {
                return false;
            }
            learn(register, value.with(Nullness.NULL), state);
        } else {
            var constants = other.constants();
            if (constants != null && constants.size() == 1 && other.nullness() == Nullness.NOT_NULL) {
                if (sameConstant(value, other) == Truth.NO) {
                    return false;
                }
                learn(register, value.with(Nullness.NOT_NULL).withConstants(constants), state);
            } else if (other.nullness() == Nullness.NOT_NULL) {
                learn(register, value.with(Nullness.NOT_NULL), state);
            }
        }
        return true;
    }

    private void assumeOther(int register, Value other, State state) {
        var value = state.get(register);
        var constants = other.constants();
        if (other.nullness() == Nullness.NULL) {
            learn(register, value.with(Nullness.NOT_NULL), state);
        } else if (constants != null && constants.size() == 1 && other.nullness() == Nullness.NOT_NULL) {
            learn(register, value.withoutConstant(constants.iterator().next()), state);
        }
    }

    private boolean assumeCall(Instruction call, boolean isTrue, State state) {
        if (isEquality(call)) {
            var a = call.arg(0);
            var b = call.arg(1);
            if (isTrue) {
                return assumeSame(a, b, state) && assumeSame(b, a, state);
            }
            assumeOther(a, state.get(b), state);
            assumeOther(b, state.get(a), state);
        } else if (!isTrue && call.symbol().endsWith("#isEmpty()")) {
            var value = state.get(call.arg(0));
            var left = value.origins().stream()
                    .filter(o -> o.kind() != Origin.Kind.IMMUTABLE_EMPTY)
                    .collect(Collectors.toCollection(TreeSet::new));
            learn(call.arg(0), value.withOrigins(left), state);
        }
        return true;
    }

    /** {@code equals} of strings and enums, which says as much as {@code ==} does. */
    private static boolean isEquality(Instruction call) {
        return switch (call.symbol()) {
            case "java.lang.String#equals(java.lang.Object)",
                    "java.lang.Enum#equals(java.lang.Object)",
                    "java.util.Objects#equals(java.lang.Object,java.lang.Object)" -> true;
            default -> false;
        };
    }

    /** Notes a new fact about a register, and about the variable or field that it is a copy of. */
    private void learn(int register, Value value, State state) {
        state.set(register, value);
        var writer = writers[register];
        for (var steps = 0; writer != Instruction.NONE && steps < MAX_CHAIN; steps++) {
            var instruction = method.code().get(writer);
            if (instruction.op() == Op.GET_FIELD) {
                var place = placeOf(instruction);
                if (place != null && state.field(place) != null) {
                    state.setField(place, value);
                }
                return;
            }
            if (instruction.op() != Op.MOVE || writers[instruction.arg(0)] == Instruction.NONE) {
                return;
            }
            state.set(instruction.arg(0), value);
            writer = writers[instruction.arg(0)];
        }
    }

    static String negated(String operator) {
        return switch (operator) {
            case "==" -> "!=";
            case "!=" -> "==";
            case "<" -> ">=";
            case ">=" -> "<";
            case ">" -> "<=";
            case "<=" -> ">";
            default -> "";
        };
    }

    private static String swapped(String operator) {
        return switch (operator) {
            case "<" -> ">";
            case "<=" -> ">=";
            case ">" -> "<";
            case ">=" -> "<=";
            default -> operator;
        };
    }

    // --- what an instruction does

    /** Changes the state as the instruction does, and says whether the next one runs. */
    private boolean step(int index, State state) {
        var i = method.code().get(index);
        switch (i.op()) {
            case CONSTANT -> write(i, constant(i), state);
            case MOVE -> write(i, state.get(i.arg(0)), state);
            case UNKNOWN, CATCH ->
                write(i, Value.ofType(i.type()).with(i.op() == Op.CATCH ? Nullness.NOT_NULL : Nullness.UNKNOWN), state);
            case GET_FIELD -> write(i, getField(i, index, state), state);
            case SET_FIELD -> setField(i, state);
            case LENGTH -> write(i, Value.UNKNOWN.with(new Range(0, Integer.MAX_VALUE)), state);
            case GET_ELEMENT, UNARY -> write(i, Value.ofType(i.type()), state);
            case NEW -> {
                call(i, index, state);
                write(i, newObject(i, index), state);
            }
            case NEW_ARRAY, LAMBDA, METHOD_REFERENCE -> write(i, newObject(i, index), state);
            case CALL, CALL_EXACT, CALL_STATIC -> {
                var result = call(i, index, state);
                if (result == null) {
                    return false;
                }
                write(i, result, state);
            }
            case BINARY -> write(i, binary(i, state), state);
            case IS_INSTANCE -> write(i, isInstance(i, state.get(i.arg(0))), state);
            case CAST -> write(i, cast(i, state.get(i.arg(0))), state);
            case RETURN, THROW -> {
                return false;
            }
            case LOCK -> state.forgetFields();
            case SET_ELEMENT, JUMP, JUMP_IF, UNLOCK -> {
                // Nothing that is kept track of.
            }
        }
        return true;
    }

    private static void write(Instruction i, Value value, State state) {
        state.forgetObject(i.to());
        state.set(i.to(), value);
    }

    private Value newObject(Instruction i, int index) {
        var origin = new Origin(Origin.Kind.NEW, i.type(), method.key(), index);
        return Value.from(origin).withType(i.type());
    }

    private static Value constant(Instruction i) {
        return switch (i.type()) {
            case "null" -> Value.NULL;
            case "boolean" -> Value.of(i.symbol().equals("true"));
            case "int", "long", "short", "byte" -> Value.UNKNOWN.with(Range.of(Long.parseLong(i.symbol())));
            case "char" -> Value.UNKNOWN.with(Range.of(i.symbol().charAt(0)));
            case "java.lang.String" -> Value.constant("\"" + i.symbol()).withType(i.type());
            default -> Value.NOT_NULL;
        };
    }

    /** Names the field of the object in a register, or null if it can change without the code here knowing. */
    private @Nullable String placeOf(Instruction i) {
        var field = program.field(i.symbol());
        if (field == null || field.isVolatile()) {
            return null;
        }
        return field.isStatic() ? "static." + i.symbol() : objectOf(i.arg(0)) + "." + i.symbol();
    }

    /** The variable that a register is a copy of, so that {@code a.x} is the same place each time it is read. */
    private int objectOf(int register) {
        var writer = writers[register];
        return writer != Instruction.NONE && method.code().get(writer).op() == Op.MOVE
                ? method.code().get(writer).arg(0)
                : register;
    }

    private Value getField(Instruction i, int index, State state) {
        var place = placeOf(i);
        var known = place == null ? null : state.field(place);
        if (known != null) {
            return known;
        }
        var field = program.field(i.symbol());
        Value value;
        if (field != null && field.isEnumConstant()) {
            value = Value.constant(i.symbol()).withType(field.type());
        } else {
            var origin = new Origin(Origin.Kind.FIELD, i.symbol(), method.key(), index);
            value = Value.ofType(i.type()).withOrigins(Set.of(origin));
        }
        if (place != null) {
            state.setField(place, value);
        }
        return value;
    }

    private void setField(Instruction i, State state) {
        state.forget(Set.of(i.symbol()));
        var place = placeOf(i);
        if (place != null) {
            state.setField(place, state.get(i.arg(i.args().size() - 1)));
        }
    }

    private static Value cast(Instruction i, Value value) {
        var target = Range.ofType(i.type());
        if (target != null) {
            var range = value.range();
            var isKept = range != null && range.min() >= target.min() && range.max() <= target.max();
            return Value.UNKNOWN.with(isKept ? range : target);
        }
        return value.with((Range) null);
    }

    private Value isInstance(Instruction i, Value value) {
        if (value.nullness() == Nullness.NULL) {
            return Value.FALSE;
        }
        if (value.nullness() == Nullness.NOT_NULL
                && value.types().stream().anyMatch(t -> program.isSubtype(t, i.type()))) {
            return Value.TRUE;
        }
        return value.notTypes().stream().anyMatch(t -> program.isSubtype(i.type(), t))
                ? Value.FALSE
                : Value.UNKNOWN.with(Range.BOOLEAN);
    }

    private static Value binary(Instruction i, State state) {
        var a = state.get(i.arg(0));
        var b = state.get(i.arg(1));
        var operator = i.symbol();
        if (!i.type().equals("boolean") || operator.equals("&") || operator.equals("|") || operator.equals("^")) {
            if (a.range() != null && b.range() != null) {
                return Value.UNKNOWN.with(Range.compute(operator, a.range(), b.range(), i.type()));
            }
            var result = Value.ofType(i.type());
            return i.type().equals("java.lang.String") ? result.with(Nullness.NOT_NULL) : result;
        }
        var result = Truth.UNKNOWN;
        if (a.range() != null && b.range() != null) {
            result = Range.compare(operator, a.range(), b.range());
        } else if (operator.equals("==") || operator.equals("!=")) {
            var same = same(a, b);
            result = operator.equals("==") ? same : same.negate();
        }
        return Value.of(result);
    }

    /** Whether two references are the same. */
    private static Truth same(Value a, Value b) {
        var isNullA = a.nullness() == Nullness.NULL;
        var isNullB = b.nullness() == Nullness.NULL;
        if (isNullA && isNullB) {
            return Truth.YES;
        }
        if (isNullA || isNullB) {
            return isOneNotNull(a, b) ? Truth.NO : Truth.UNKNOWN;
        }
        return sameConstant(a, b);
    }

    private static Truth sameConstant(Value a, Value b) {
        var left = a.constants();
        var right = b.constants();
        if (!isOneNotNull(a, b)) {
            return Truth.UNKNOWN;
        }
        var areNotNull = a.nullness() == Nullness.NOT_NULL && b.nullness() == Nullness.NOT_NULL;
        if (left != null && right != null) {
            if (left.stream().noneMatch(right::contains)) {
                return Truth.NO;
            }
            return areNotNull && left.size() == 1 && right.size() == 1 ? Truth.YES : Truth.UNKNOWN;
        }
        var isExcluded =
                (left != null && a.nullness() == Nullness.NOT_NULL && b.not().containsAll(left))
                        || (right != null
                                && b.nullness() == Nullness.NOT_NULL
                                && a.not().containsAll(right));
        return isExcluded ? Truth.NO : Truth.UNKNOWN;
    }

    private static boolean isOneNotNull(Value a, Value b) {
        return a.nullness() == Nullness.NOT_NULL || b.nullness() == Nullness.NOT_NULL;
    }

    /** What a call returns, or null if it never does. */
    private @Nullable Value call(Instruction i, int index, State state) {
        if (isEquality(i)) {
            return Value.of(same(state.get(i.arg(0)), state.get(i.arg(1))));
        }
        var library = Library.result(i, method, index);
        if (library != null) {
            return library;
        }
        if (program.targets(i).isEmpty()) {
            // A library may call back, but only code that it is given.
            if (Library.waitsForOthers(i) || i.args().stream().anyMatch(a -> isOfProgram(state.get(a)))) {
                state.forgetFields();
            }
            return unknownResult(i, index);
        }
        var targets = program.allTargets(i);
        if (targets.isEmpty()) {
            state.forgetFields();
            return unknownResult(i, index);
        }
        Value result = null;
        for (var target : targets) {
            var summary = summaries.of(target);
            if (summary == null) {
                state.forgetFields();
                return unknownResult(i, index);
            }
            if (summary.writesAnything()) {
                state.forgetFields();
            } else {
                state.forget(summary.writes());
            }
            var returned = summary.returned();
            if (returned != null) {
                var here = atCall(returned, i, state);
                result = result == null ? here : result.join(here);
            }
        }
        return result;
    }

    private boolean isOfProgram(Value value) {
        for (var origin : value.origins()) {
            var isGiven = origin.kind() == Origin.Kind.PARAMETER;
            var type = origin.kind() == Origin.Kind.NEW ? program.type(origin.what()) : null;
            if (isGiven || (type != null && type.isInProgram()) || origin.what().isEmpty()) {
                return true;
            }
        }
        return value.origins().isEmpty() && value.range() == null && value.constants() == null;
    }

    private Value unknownResult(Instruction i, int index) {
        return Value.ofType(i.type())
                .withOrigins(Set.of(new Origin(Origin.Kind.CALL, i.symbol(), method.key(), index)));
    }

    /** What a method returns in terms of the arguments that it is given here. */
    private static Value atCall(Value returned, Instruction i, State state) {
        var origins = new TreeSet<Origin>();
        Value given = null;
        for (var origin : returned.origins()) {
            if (origin.kind() == Origin.Kind.PARAMETER) {
                var register = i.argumentFor(Integer.parseInt(origin.what()));
                if (register == Instruction.NONE) {
                    return returned.withOrigins(Set.of());
                }
                var argument = state.get(register);
                if (argument.origins().isEmpty()) {
                    return returned.withOrigins(Set.of());
                }
                origins.addAll(argument.origins());
                given = argument;
            } else {
                origins.add(origin);
            }
        }
        // A method that only hands a parameter back returns what it got.
        return given != null && returned.origins().size() == 1 && returned.nullness() == Nullness.UNKNOWN
                ? given
                : returned.withOrigins(origins);
    }

    /** The returned value, or null if the method never returns. Values of its own registers mean nothing outside. */
    @Nullable Value returned() {
        var results = new ArrayList<Value>();
        forEach((index, instruction, state) -> {
            if (instruction.op() == Op.RETURN) {
                results.add(instruction.args().isEmpty() ? Value.UNKNOWN : state.get(instruction.arg(0)));
            }
        });
        return results.stream().reduce(Value::join).orElse(null);
    }
}
