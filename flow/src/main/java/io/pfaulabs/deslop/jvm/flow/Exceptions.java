package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** The exceptions that leave each method, through the calls and the handlers of the whole program. */
public final class Exceptions {
    /** Why an exception leaves a method. */
    public enum Reason {
        /** The code throws it. */
        THROWN,
        /** The code throws it in place of one that it caught. */
        TRANSLATED,
        /** A method of a library says that it throws it. */
        LIBRARY,
        /** A method of the program throws it. */
        CALLED
    }

    /**
     * How an exception leaves a method.
     *
     * @param causes the exceptions that it takes the place of
     * @param at the instruction that throws it
     * @param from the method that it comes from if the instruction calls one
     */
    public record Escape(
            String type,
            Reason reason,
            Set<String> causes,
            Instruction at,
            @Nullable Method from) {
        private static Escape called(String type, Instruction at, @Nullable Method from) {
            return new Escape(type, Reason.CALLED, Set.of(), at, from);
        }

        private static Escape library(String type, Instruction at) {
            return new Escape(type, Reason.LIBRARY, Set.of(), at, null);
        }
    }

    /** One step on the way of an exception, from the method asked about down to the origin. */
    public record Step(Method method, Escape escape) {}

    /** Stands for whatever the function in a parameter throws. */
    private static final String PARAMETER = "parameter#";

    private static final String RETHROW = "rethrow";
    /** Exceptions of these packages mostly tell of mistakes in the code. */
    private static final List<String> INSIDE_PACKAGES =
            List.of("java.lang.", "java.util.", "java.security.", "org.springframework.beans.");

    private static final String THROWABLE = "java.lang.Throwable";
    private static final String EXCEPTION = "java.lang.Exception";

    private static final int MAX_ROUNDS = 40;

    /** What an argument of a call is if it is a function: its code, or a parameter that holds it. */
    private record Argument(List<Method> functions, List<String> libraryThrows, int parameter) {}

    /**
     * What does not change about an instruction that exceptions can come from.
     *
     * @param runs the numbers of the arguments that the call runs before it returns
     * @param rethrows the handler whose exception is thrown again, or {@link Instruction#NONE}
     * @param translates the handlers whose exceptions a new one takes the place of
     */
    private record Source(
            Instruction instruction,
            List<Region> handlers,
            List<Method> targets,
            List<String> libraryThrows,
            List<Argument> arguments,
            List<Integer> runs,
            int rethrows,
            List<Integer> translates) {}

    private final FlowProgram program;
    private final Functions functions;
    private final Map<String, List<Source>> sources = new HashMap<>();
    /** The escapes of each method by the type of the exception. */
    private final Map<String, Map<String, Escape>> byMethod = new HashMap<>();

    public Exceptions(FlowProgram program) {
        this.program = program;
        this.functions = new Functions(program);
        program.methods().forEach(m -> sources.put(m.key(), sourcesOf(m)));
        var callers = callers();
        var pending = new TreeSet<>(sources.keySet());
        // Round by round, so that the way found first is a shortest one.
        for (var round = 0; round < MAX_ROUNDS && !pending.isEmpty(); round++) {
            var found = new TreeMap<String, Map<String, Escape>>();
            for (var key : pending) {
                var known = byMethod.getOrDefault(key, Map.of());
                var escapes = escapes(sources.getOrDefault(key, List.of()));
                removeUndeclared(program.method(key), escapes);
                if (!known.keySet().containsAll(escapes.keySet())) {
                    escapes.putAll(known);
                    found.put(key, escapes);
                }
            }
            byMethod.putAll(found);
            pending.clear();
            found.keySet().forEach(key -> pending.addAll(callers.getOrDefault(key, List.of())));
        }
    }

    /**
     * A method that lets every exception of a call through has to declare it, or the compiler rejects it. If it does not, a
     * handler catches more than the types tell.
     */
    private void removeUndeclared(@Nullable Method method, Map<String, Escape> escapes) {
        if (method != null && !method.isFunction()) {
            for (var broad : List.of(THROWABLE, EXCEPTION)) {
                if (method.thrown().stream().noneMatch(declared -> program.isSubtype(broad, declared))) {
                    escapes.remove(broad);
                }
            }
        }
    }

    /** Which methods have to be looked at again when what a method throws changes. */
    private Map<String, List<String>> callers() {
        var callers = new HashMap<String, List<String>>();
        for (var method : program.methods()) {
            var callees = new TreeSet<String>();
            for (var source : sources.getOrDefault(method.key(), List.of())) {
                source.targets().forEach(m -> callees.add(m.key()));
                source.arguments().forEach(a -> a.functions().forEach(m -> callees.add(m.key())));
            }
            callees.forEach(callee ->
                    callers.computeIfAbsent(callee, k -> new ArrayList<>()).add(method.key()));
        }
        return callers;
    }

    private List<Source> sourcesOf(Method method) {
        var result = new ArrayList<Source>();
        for (var index = 0; index < method.code().size(); index++) {
            var instruction = method.code().get(index);
            if (instruction.op() == Op.THROW) {
                if (!instruction.symbol().equals(RETHROW)) {
                    result.add(throwing(method, index, instruction));
                }
            } else if (instruction.isCall() || instruction.op() == Op.NEW) {
                var source = calling(method, index, instruction);
                if (!source.targets().isEmpty()
                        || !source.libraryThrows().isEmpty()
                        || !source.runs().isEmpty()) {
                    result.add(source);
                }
            }
        }
        return result;
    }

    /** The handlers around an instruction. After a {@code finally} an exception goes on to the regions around it. */
    private static List<Region> handlersAround(Method method, int index) {
        return method.regions().stream()
                .filter(r -> r.covers(index) && !r.types().isEmpty())
                .toList();
    }

    private static Source throwing(Method method, int index, Instruction instruction) {
        var handler = handlerOf(method, instruction.arg(0));
        var translates = method.regions().stream()
                .filter(r -> !r.types().isEmpty() && isInHandler(method, r.handler(), index))
                .map(Region::handler)
                .distinct()
                .toList();
        return new Source(
                instruction,
                handlersAround(method, index),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                handler,
                translates);
    }

    private Source calling(Method method, int index, Instruction call) {
        var possible = program.targets(call);
        var targets = program.fewTargets(call);
        var library = possible.isEmpty() ? program.libraryMethod(call.symbol()) : null;
        var arguments = new ArrayList<Argument>();
        var runs = new ArrayList<Integer>();
        var runsAll = possible.isEmpty() && functions.runsItsArguments(call);
        for (var i = 0; i < call.args().size(); i++) {
            arguments.add(argument(method, call.arg(i)));
            if (runsAll || (i == 0 && functions.isInvocation(call))) {
                runs.add(i);
            }
        }
        return new Source(
                call,
                handlersAround(method, index),
                targets,
                library == null ? List.of() : library.thrown(),
                arguments,
                runs,
                Instruction.NONE,
                List.of());
    }

    private Argument argument(Method method, int register) {
        var parameter = method.parameters().indexOf(register);
        if (parameter >= 0) {
            return new Argument(List.of(), List.of(), parameter);
        }
        var code = new ArrayList<Method>();
        var libraryThrows = new TreeSet<String>();
        for (var function : functions.in(method, register)) {
            code.addAll(functions.targets(function));
            var called = function.op() == Op.METHOD_REFERENCE ? program.libraryMethod(function.symbol()) : null;
            if (called != null) {
                libraryThrows.addAll(called.thrown());
            }
        }
        return new Argument(code, List.copyOf(libraryThrows), Instruction.NONE);
    }

    /** Whether the world outside of the program causes the exception, rather than a mistake in the code. */
    public static boolean isFromOutside(String exception) {
        return INSIDE_PACKAGES.stream().noneMatch(exception::startsWith) || exception.endsWith(".TimeoutException");
    }

    /** What leaves the method, sorted by the type of the exception. */
    public List<Escape> of(Method method) {
        return byMethod.getOrDefault(method.key(), Map.of()).values().stream()
                .filter(e -> !e.type().startsWith(PARAMETER))
                .toList();
    }

    /** The way of an exception from {@code method} down to the code that throws it. */
    public List<Step> path(Method method, Escape escape) {
        var steps = new ArrayList<Step>();
        var current = method;
        Escape next = escape;
        while (current != null && next != null && steps.size() < MAX_ROUNDS) {
            steps.add(new Step(current, next));
            current = next.from();
            next = current == null
                    ? null
                    : byMethod.getOrDefault(current.key(), Map.of()).get(next.type());
        }
        return steps;
    }

    private Map<String, Escape> escapes(List<Source> sources) {
        var escapes = new TreeMap<String, Escape>();
        // What each handler catches, for code that throws it again.
        var caught = new HashMap<Integer, Set<String>>();
        int known;
        do {
            known = escapes.size() + count(caught);
            for (var source : sources) {
                for (var thrown : thrownBy(source, caught)) {
                    if (pass(source, thrown, caught)) {
                        escapes.putIfAbsent(thrown.type(), thrown);
                    }
                }
            }
        } while (escapes.size() + count(caught) > known);
        return escapes;
    }

    private static int count(Map<Integer, Set<String>> caught) {
        return caught.values().stream().mapToInt(Set::size).sum();
    }

    /** Sends an exception to the handlers around the instruction, and says whether it gets past them. */
    private boolean pass(Source source, Escape thrown, Map<Integer, Set<String>> caught) {
        for (var region : source.handlers()) {
            for (var type : region.types()) {
                // What is left of `Throwable` after `catch (Exception e)` are errors, which nobody expects.
                var isCaught =
                        isSubtype(thrown.type(), type) || (thrown.type().equals(THROWABLE) && type.equals(EXCEPTION));
                if (isCaught || program.isSubtype(type, thrown.type())) {
                    caught.computeIfAbsent(region.handler(), k -> new TreeSet<>())
                            .add(isCaught ? thrown.type() : type);
                }
                if (isCaught) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isSubtype(String thrown, String caught) {
        return program.isSubtype(thrown.startsWith(PARAMETER) ? "java.lang.RuntimeException" : thrown, caught);
    }

    private List<Escape> thrownBy(Source source, Map<Integer, Set<String>> caught) {
        var at = source.instruction();
        var result = new ArrayList<Escape>();
        if (source.rethrows() != Instruction.NONE) {
            caught.getOrDefault(source.rethrows(), Set.of())
                    .forEach(type -> result.add(new Escape(type, Reason.TRANSLATED, Set.of(type), at, null)));
        } else if (at.op() == Op.THROW) {
            var causes = new TreeSet<String>();
            source.translates().forEach(handler -> causes.addAll(caught.getOrDefault(handler, Set.of())));
            var reason = source.translates().isEmpty() ? Reason.THROWN : Reason.TRANSLATED;
            result.add(new Escape(at.type(), reason, causes, at, null));
        }
        source.libraryThrows().forEach(type -> result.add(Escape.library(type, at)));
        for (var target : source.targets()) {
            for (var escape : byMethod.getOrDefault(target.key(), Map.of()).values()) {
                if (escape.type().startsWith(PARAMETER)) {
                    var number = Integer.parseInt(escape.type().substring(PARAMETER.length()));
                    var argument = at.args().indexOf(at.argumentFor(number));
                    if (argument >= 0) {
                        run(source.arguments().get(argument), at, result);
                    }
                } else {
                    result.add(Escape.called(escape.type(), at, target));
                }
            }
        }
        source.runs().forEach(i -> run(source.arguments().get(i), at, result));
        return List.copyOf(result);
    }

    /** Adds what a function throws that the instruction runs. */
    private void run(Argument function, Instruction at, List<Escape> result) {
        if (function.parameter() != Instruction.NONE) {
            result.add(Escape.called(PARAMETER + function.parameter(), at, null));
        }
        function.libraryThrows().forEach(type -> result.add(Escape.library(type, at)));
        for (var target : function.functions()) {
            for (var escape : byMethod.getOrDefault(target.key(), Map.of()).values()) {
                if (!escape.type().startsWith(PARAMETER)) {
                    result.add(Escape.called(escape.type(), at, target));
                }
            }
        }
    }

    /** Whether the instruction uses what the handler caught, such as the cause of a new exception. */
    private static boolean isInHandler(Method method, int handler, int thrown) {
        var catches = method.code().get(handler);
        var tainted = new TreeSet<Integer>();
        tainted.add(catches.to());
        var code = method.code();
        for (var index = handler + 1; index <= thrown; index++) {
            var instruction = code.get(index);
            if (instruction.args().stream().anyMatch(tainted::contains)) {
                if (index == thrown) {
                    return true;
                }
                if (instruction.to() != Instruction.NONE) {
                    tainted.add(instruction.to());
                }
            }
        }
        return false;
    }

    /** The handler whose exception is in the register, or {@link Instruction#NONE}. */
    private static int handlerOf(Method method, int register) {
        var code = method.code();
        var current = register;
        for (var steps = 0; steps < 4; steps++) {
            var writers = new ArrayList<Integer>();
            for (var index = 0; index < code.size(); index++) {
                if (code.get(index).to() == current) {
                    writers.add(index);
                }
            }
            if (writers.size() != 1) {
                return Instruction.NONE;
            }
            var writer = code.get(writers.get(0));
            if (writer.op() == Op.CATCH) {
                return writers.get(0);
            }
            if (writer.op() != Op.MOVE) {
                return Instruction.NONE;
            }
            current = writer.arg(0);
        }
        return Instruction.NONE;
    }
}
