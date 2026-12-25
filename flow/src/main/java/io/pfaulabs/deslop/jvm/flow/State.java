package io.pfaulabs.deslop.jvm.flow;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/** What is known at one point of a method: the value of each register and of the fields that the code has seen. */
public final class State {
    private final Value[] registers;
    /** The values of fields by the object that they belong to. Any code that may write a field drops it. */
    private final TreeMap<String, Value> fields;

    State(int size) {
        registers = new Value[size];
        Arrays.fill(registers, Value.UNKNOWN);
        fields = new TreeMap<>();
    }

    private State(State other) {
        registers = other.registers.clone();
        fields = new TreeMap<>(other.fields);
    }

    State copy() {
        return new State(this);
    }

    public Value get(int register) {
        return registers[register];
    }

    void set(int register, Value value) {
        registers[register] = value;
    }

    @Nullable Value field(String place) {
        return fields.get(place);
    }

    void setField(String place, Value value) {
        fields.put(place, value);
    }

    /** Forgets the fields that something may have written, given by their keys. */
    void forget(Set<String> written) {
        if (!fields.isEmpty()) {
            fields.keySet().removeIf(place -> written.contains(place.substring(place.indexOf('.') + 1)));
        }
    }

    void forgetFields() {
        fields.clear();
    }

    /** Forgets the fields of the object that a register held, because the register gets another one. */
    void forgetObject(int register) {
        if (!fields.isEmpty()) {
            var prefix = register + ".";
            fields.keySet().removeIf(place -> place.startsWith(prefix));
        }
    }

    /** Takes over what is true in both states, and says whether that is less than before. */
    boolean join(State other, boolean widen) {
        var isChanged = false;
        for (var i = 0; i < registers.length; i++) {
            var joined = registers[i].join(other.registers[i]);
            if (!joined.equals(registers[i])) {
                registers[i] = widen ? widened(registers[i], joined) : joined;
                isChanged = true;
            }
        }
        for (Map.Entry<String, Value> field : Map.copyOf(fields).entrySet()) {
            var theirs = other.fields.get(field.getKey());
            var joined = theirs == null ? null : field.getValue().join(theirs);
            if (joined == null) {
                fields.remove(field.getKey());
                isChanged = true;
            } else if (!joined.equals(field.getValue())) {
                fields.put(field.getKey(), widen ? widened(field.getValue(), joined) : joined);
                isChanged = true;
            }
        }
        return isChanged;
    }

    /** Gives up on a number that changes with every round of a loop. */
    private static Value widened(Value before, Value after) {
        var old = before.range();
        var range = after.range();
        if (old == null || range == null || old.equals(range)) {
            return after;
        }
        return after.with(new Range(
                range.min() < old.min() ? Long.MIN_VALUE : range.min(),
                range.max() > old.max() ? Long.MAX_VALUE : range.max()));
    }
}
