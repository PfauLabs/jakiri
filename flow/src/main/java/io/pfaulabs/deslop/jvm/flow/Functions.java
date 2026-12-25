package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Which function literals and method references a register may hold, and which calls run them. */
public final class Functions {
    private static final int MAX_MOVES = 5;
    private static final int MAX_FIELDS = 2;

    /** Methods of these packages that take a function run it before they return. */
    private static final Set<String> RUNS_NOW = Set.of("java.util", "java.util.stream", "java.util.function");

    private static final Set<String> COLLECTS_ONLY = Set.of("java.util.Comparator", "java.util.stream.Collectors");

    private final FlowProgram program;
    /** Where each field is written, for fields that hold a function. */
    private final Map<String, List<Write>> fieldWrites = new HashMap<>();

    private record Write(Method method, int register) {}

    public Functions(FlowProgram program) {
        this.program = program;
        for (var method : program.methods()) {
            for (var instruction : method.code()) {
                if (instruction.op() == Op.SET_FIELD) {
                    var value = instruction.arg(instruction.args().size() - 1);
                    fieldWrites
                            .computeIfAbsent(instruction.symbol(), k -> new ArrayList<>())
                            .add(new Write(method, value));
                }
            }
        }
    }

    /**
     * The methods of the program that run when something runs the object in a register.
     *
     * @param interfaceMethod what is called on it, such as {@code java.lang.Runnable#run()}
     */
    public List<Method> codeOf(Method method, int register, String interfaceMethod) {
        var result = new LinkedHashSet<Method>();
        collectCode(method, register, interfaceMethod, result, 0);
        return List.copyOf(result);
    }

    private void collectCode(Method method, int register, String interfaceMethod, Set<Method> result, int depth) {
        if (method.hasReceiver()
                && !method.parameters().isEmpty()
                && register == method.parameters().get(0)) {
            implementation(method.owner(), interfaceMethod, result);
        }
        for (var origin : origins(method, register)) {
            switch (origin.op()) {
                case LAMBDA, METHOD_REFERENCE -> result.addAll(targets(origin));
                case NEW -> implementation(origin.type(), interfaceMethod, result);
                case GET_FIELD -> {
                    if (depth < MAX_FIELDS) {
                        for (var write : fieldWrites.getOrDefault(origin.symbol(), List.of())) {
                            collectCode(write.method(), write.register(), interfaceMethod, result, depth + 1);
                        }
                    }
                }
                default -> {
                    // Not known.
                }
            }
        }
    }

    /** The method that an object of the type runs, its own or that of the nearest superclass. */
    private void implementation(String type, String interfaceMethod, Set<Method> result) {
        var candidates = program.overriders(interfaceMethod).stream()
                .filter(m -> !m.isAbstract() && program.isSubtype(type, m.owner()))
                .toList();
        candidates.stream()
                .filter(m -> candidates.stream()
                        .noneMatch(o -> !o.owner().equals(m.owner()) && program.isSubtype(o.owner(), m.owner())))
                .forEach(result::add);
    }

    /** The instructions whose results the program puts into a field. */
    public List<Instruction> writtenTo(String field) {
        return fieldWrites.getOrDefault(field, List.of()).stream()
                .flatMap(w -> origins(w.method(), w.register()).stream())
                .toList();
    }

    /** The code that a {@link Op#LAMBDA} or {@link Op#METHOD_REFERENCE} runs, as far as it is in the program. */
    List<Method> targets(Instruction function) {
        var declared = program.method(function.symbol());
        if (function.op() == Op.LAMBDA) {
            return declared == null ? List.of() : List.of(declared);
        }
        var result = new ArrayList<Method>();
        if (declared != null && !declared.isAbstract()) {
            result.add(declared);
        }
        if (declared == null || declared.isAbstract()) {
            program.overriders(function.symbol()).stream()
                    .filter(m -> !m.isAbstract())
                    .forEach(result::add);
        }
        return result.size() > FlowProgram.MAX_TARGETS ? List.of() : List.copyOf(result);
    }

    /** The functions that a register may hold, as far as the method itself says so. */
    List<Instruction> in(Method method, int register) {
        return origins(method, register).stream()
                .filter(i -> i.op() == Op.LAMBDA || i.op() == Op.METHOD_REFERENCE)
                .toList();
    }

    /** The instructions whose results a register may hold, behind copies and casts. */
    public List<Instruction> origins(Method method, int register) {
        var found = new ArrayList<Instruction>();
        var seen = new TreeSet<Integer>();
        var registers = new TreeSet<Integer>(Set.of(register));
        for (var steps = 0; steps < MAX_MOVES && !registers.isEmpty(); steps++) {
            var next = new TreeSet<Integer>();
            for (var instruction : method.code()) {
                if (registers.contains(instruction.to())) {
                    if (instruction.op() == Op.MOVE || instruction.op() == Op.CAST) {
                        next.add(instruction.arg(0));
                    } else {
                        found.add(instruction);
                    }
                }
            }
            seen.addAll(registers);
            next.removeAll(seen);
            registers = next;
        }
        return found;
    }

    /** Whether the instruction calls the method of a functional interface that is not in the program. */
    boolean isInvocation(Instruction call) {
        if (call.op() != Op.CALL) {
            return false;
        }
        var owner = call.symbol().substring(0, Math.max(0, call.symbol().indexOf('#')));
        return owner.startsWith("java.util.function.")
                || owner.equals("java.lang.Runnable")
                || owner.equals("java.util.concurrent.Callable");
    }

    /** Whether a library method runs the functions it is given before it returns. */
    boolean runsItsArguments(Instruction call) {
        var owner = call.symbol().substring(0, Math.max(0, call.symbol().indexOf('#')));
        var dot = owner.lastIndexOf('.');
        if (dot > 0 && RUNS_NOW.contains(owner.substring(0, dot))) {
            return !COLLECTS_ONLY.contains(owner);
        }
        return owner.equals("java.lang.Iterable") || owner.startsWith("java.util.concurrent.Concurrent");
    }
}
