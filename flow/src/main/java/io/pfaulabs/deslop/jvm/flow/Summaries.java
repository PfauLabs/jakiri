package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** What a call of each method does, as far as the caller can tell. */
public final class Summaries {
    /**
     * What one method does.
     *
     * @param returned what the method returns, or null if it never does
     * @param writes the fields that it may write, itself or through others
     * @param writesAnything whether any field may change, because it runs code that is not known or waits for other threads
     */
    record Summary(@Nullable Value returned, Set<String> writes, boolean writesAnything) {}

    private static final int MAX_WRITES = 60;

    private final FlowProgram program;
    private final Map<String, Summary> byMethod = new HashMap<>();

    public Summaries(FlowProgram program) {
        this.program = program;
        var started = new HashSet<String>();
        for (var method : program.methods()) {
            summarize(method, started);
        }
    }

    /** What is known about the method, or null if it is still being looked at because it calls itself. */
    @Nullable Summary of(Method method) {
        return byMethod.get(method.key());
    }

    public Values valuesOf(Method method) {
        return new Values(program, this, method);
    }

    /** Looks at the methods that this one calls first, without recursion, since chains of calls get long. */
    private void summarize(Method first, Set<String> started) {
        var stack = new ArrayDeque<Method>();
        stack.push(first);
        while (!stack.isEmpty()) {
            var method = stack.element();
            if (byMethod.containsKey(method.key())) {
                stack.pop();
                continue;
            }
            if (started.add(method.key())) {
                for (var instruction : method.code()) {
                    if (instruction.isCall() || instruction.op() == Op.NEW) {
                        for (var target : program.targets(instruction)) {
                            if (!started.contains(target.key())) {
                                stack.push(target);
                            }
                        }
                    }
                }
                if (!stack.element().equals(method)) {
                    continue;
                }
            }
            stack.pop();
            byMethod.put(method.key(), summaryOf(method));
        }
    }

    private Summary summaryOf(Method method) {
        if (method.code().isEmpty()) {
            return new Summary(Value.UNKNOWN, Set.of(), true);
        }
        var writes = new TreeSet<String>();
        var writesAnything = !method.lock().isEmpty();
        for (var instruction : method.code()) {
            writesAnything |= Library.waitsForOthers(instruction);
            if (instruction.op() == Op.SET_FIELD) {
                writes.add(instruction.symbol());
            } else if (instruction.isCall() || instruction.op() == Op.NEW) {
                var all = program.targets(instruction);
                writesAnything |=
                        !all.isEmpty() && program.allTargets(instruction).isEmpty();
                for (var target : all) {
                    var summary = byMethod.get(target.key());
                    if (summary == null) {
                        // Part of a circle, which is not worth another round.
                        writesAnything |= !target.key().equals(method.key());
                    } else {
                        writes.addAll(summary.writes());
                        writesAnything |= summary.writesAnything();
                    }
                }
            }
        }
        writesAnything |= writes.size() > MAX_WRITES;
        var values = valuesOf(method);
        var returned = values.isUnknown() ? Value.UNKNOWN : values.returned();
        return new Summary(returned, writesAnything ? Set.of() : Collections.unmodifiableSet(writes), writesAnything);
    }
}
