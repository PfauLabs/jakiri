package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Finds maps that keep what a function made of more than the key, as in
/// `prices.computeIfAbsent(product, p -> load(p, currency))`.
@RequiredArgsConstructor
final class ComputedCacheKeys {
    private static final Pattern LOOKUP = Pattern.compile("java\\.util\\..*Map#computeIfAbsent\\(.*"
            + "|com\\.github\\.benmanes\\.caffeine\\.cache\\.Cache#get\\(.*"
            + "|com\\.google\\.common\\.cache\\.Cache#get\\(.*");
    /// Types whose values say all that there is to them, unlike a service.
    private static final Pattern SIMPLE = Pattern.compile("[a-z]+|java\\.lang\\.(?:String|Integer|Long|Short|Byte"
            + "|Character|Boolean|Double|Float|Class)|java\\.(?:time|math)\\..*|java\\.util\\.(?:UUID|Locale)");

    private static final Set<Op> CREATIONS = Set.of(Op.NEW, Op.NEW_ARRAY);
    private static final Pattern FACTORY = Pattern.compile("of|copyOf|builder|(?:create|new)(?:[A-Z]\\w*)?");
    private static final Set<String> PROVIDERS = Set.of("Bean", "Produces", "Provides");
    private static final int MAX_CALLS = 4;
    private static final int MAX_WAYS = 64;

    private final CodeFlow flow;
    private @Nullable Set<String> shortLived;

    /// @param value the register of what the key leaves out
    /// @param from a call that passes any value, or null if the method itself gets it from outside
    record Missing(
            Method method,
            Instruction lookup,
            int value,
            @Nullable Caller from) {}

    /// The calls that lead to a method, the nearest one first.
    ///
    /// @param isCut whether there are more calls before them
    private record Way(List<Caller> calls, boolean isCut) {}

    /// Something that comes from outside of the program: a parameter that no call passes, or what its getter returns.
    ///
    /// @param base the parameter
    /// @param getter the key of the getter, or an empty string
    /// @param isOfFunction whether a library passes it to a function, such as an element of a list
    /// @param isRequest whether each request has another one, whose parts have nothing to do with each other
    private record Input(String base, String getter, boolean isSimple, boolean isOfFunction, boolean isRequest) {
        String name() {
            return base + " " + getter;
        }
    }

    /// What a value is made of.
    private static final class Origin {
        private final Map<String, Input> inputs = new TreeMap<>();
        private final Set<String> constants = new TreeSet<>();
        /// The fields of the object itself that are in it.
        private final Set<String> fields = new TreeSet<>();
        /// Whether nobody knows about something else in it.
        private boolean isUnknown;

        boolean isFixed() {
            return !isUnknown && inputs.isEmpty();
        }
    }

    List<Missing> find() {
        var result = new ArrayList<Missing>();
        for (var method : flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL && LOOKUP.matcher(i.symbol()).matches() && isShared(method, i.arg(0))) {
                    addMissing(method, i, result);
                }
            }
        }
        return result;
    }

    /// Whether the map is a field of something that stays, and not of a helper for one call.
    private boolean isShared(Method method, int map) {
        var origins = flow.functions().origins(method, map);
        return !origins.isEmpty()
                && origins.stream()
                        .allMatch(o -> o.op() == Op.GET_FIELD
                                && (o.args().isEmpty()
                                        || (o.arg(0) == method.self()
                                                && !shortLived().contains(method.owner()))));
    }

    /// The classes that the program makes objects of, without giving them to a field, to another new object or to
    /// the container.
    private Set<String> shortLived() {
        if (shortLived == null) {
            shortLived = new TreeSet<>();
            for (var method : flow.reportableMethods()) {
                for (var i : method.code()) {
                    if (i.op() == Op.NEW && !shortLived.contains(i.type()) && !isKept(method, i.to())) {
                        shortLived.add(i.type());
                    }
                }
            }
        }
        return shortLived;
    }

    private boolean isKept(Method method, int created) {
        var copies = CodeFlow.copiesOf(method, created);
        var declaration = flow.components().declaration(method.key());
        var isProvider = declaration != null
                && declaration.annotations().stream().anyMatch(a -> PROVIDERS.contains(a.simpleName()));
        return method.code().stream()
                .anyMatch(i -> (i.op() == Op.SET_FIELD && copies.contains(CodeFlow.written(i)))
                        || (i.op() == Op.NEW && i.args().stream().anyMatch(copies::contains))
                        || (isProvider
                                && i.op() == Op.RETURN
                                && i.args().stream().anyMatch(copies::contains)));
    }

    private void addMissing(Method method, Instruction lookup, List<Missing> result) {
        var ways = new ArrayList<Way>();
        for (var function : flow.functions().origins(method, lookup.arg(2))) {
            // `this::load` only gets the key, and `source` of a caller stands for all that it uses.
            var code = function.op() == Op.LAMBDA ? flow.program().method(function.symbol()) : null;
            if (code == null || isNewObject(code)) {
                continue;
            }
            if (ways.isEmpty()) {
                addWays(method, List.of(), ways);
            }
            for (var at = 0; at < function.args().size(); at++) {
                var value = function.arg(at);
                if (value != method.self() && isUsedIn(code, code.captured().get(at)) && !isCompared(method, value)) {
                    var found = wayWithAnyValue(method, lookup.arg(1), value, ways);
                    if (found != null) {
                        var calls = found.calls();
                        result.add(new Missing(method, lookup, value, calls.isEmpty() ? null : calls.get(0)));
                    }
                }
            }
        }
    }

    /// Whether the function makes an object of its own for the key, such as a counter or a pool. That is no cache.
    private boolean isNewObject(Method function) {
        return returned(function).allMatch(r -> isCreation(function, r, 0));
    }

    /// `new Room(id, owner)` or `Room.builder().owner(owner).build()`, but not `new Price(load(id))`.
    private boolean isCreation(Method function, int register, int depth) {
        var origins = flow.functions().origins(function, register);
        return !origins.isEmpty()
                && depth < MAX_CALLS * 2
                && origins.stream().allMatch(o -> {
                    var isOnCreation = o.op() == Op.CALL && isCreation(function, o.arg(0), depth + 1);
                    var isFactory = o.op() == Op.CALL_STATIC
                            && FACTORY.matcher(o.name()).matches();
                    return (CREATIONS.contains(o.op()) || isFactory || isOnCreation)
                            && Stream.concat(
                                            o.args().stream().skip(isOnCreation ? 1 : 0),
                                            o.op() == Op.NEW_ARRAY
                                                    ? filledWith(function, o.to()).stream()
                                                    : Stream.of())
                                    .allMatch(a -> isPlain(function, a) || isCreation(function, a, depth + 1));
                });
    }

    /// Whether a value is a parameter, a constant or a field, without any work.
    private boolean isPlain(Method function, int register) {
        return flow.functions().origins(function, register).stream()
                .allMatch(o -> o.op() == Op.CONSTANT || o.op() == Op.GET_FIELD);
    }

    private static Stream<Integer> returned(Method method) {
        return method.code().stream()
                .filter(i -> i.op() == Op.RETURN && !i.args().isEmpty())
                .map(i -> i.arg(0));
    }

    /// Whether the function makes its result of the value, instead of just returning it.
    private static boolean isUsedIn(Method function, int register) {
        var made = CodeFlow.madeOf(function, List.of(register));
        var copies = CodeFlow.copiesOf(function, register);
        return returned(function).anyMatch(r -> made.contains(r) && !copies.contains(r));
    }

    /// Whether the method looks at the value first, as in `if (currency.equals("EUR"))`. A check for null does not
    /// count.
    private boolean isCompared(Method method, int value) {
        var index = CodeFlow.parameterIn(method, value);
        var copies = CodeFlow.copiesOf(
                method, index < 0 ? value : method.parameters().get(index));
        return method.code().stream()
                .filter(i -> i.isCall() || i.op() == Op.BINARY)
                .filter(i -> i.args().stream().anyMatch(copies::contains))
                .filter(i ->
                        Set.of("==", "!=", "equals", "equalsIgnoreCase").contains(i.isCall() ? i.name() : i.symbol()))
                .anyMatch(i -> i.args().stream().noneMatch(a -> flow.isNull(method, a)));
    }

    /// The first way that passes a value which the key says nothing about. Null if there is none.
    private @Nullable Way wayWithAnyValue(Method method, int key, int value, List<Way> ways) {
        if (CodeFlow.madeOf(method, List.of(value)).contains(key)) {
            return null;
        }
        var fixed = new TreeMap<String, Set<String>>();
        for (var way : ways) {
            var keyOrigin = origin(method, key, way);
            var valueOrigin = origin(method, value, way);
            if (isIndependent(keyOrigin, valueOrigin) || isLeftOut(method, key, value, way)) {
                return way;
            }
            // `rate(product, "EUR")` here and `rate(product, "USD")` there
            var isAnyKey = !keyOrigin.inputs.isEmpty() && keyOrigin.constants.isEmpty() && keyOrigin.fields.isEmpty();
            if (valueOrigin.isFixed()
                    && valueOrigin.fields.isEmpty()
                    && !valueOrigin.constants.isEmpty()
                    && !keyOrigin.isUnknown
                    && (isAnyKey || keyOrigin.isFixed())) {
                var others = fixed.putIfAbsent(keyOrigin.constants + " " + keyOrigin.fields, valueOrigin.constants);
                if (others != null && !others.equals(valueOrigin.constants)) {
                    return way;
                }
            }
        }
        return null;
    }

    private static boolean isIndependent(Origin key, Origin value) {
        if (key.isUnknown) {
            return false;
        }
        if (key.inputs.isEmpty()) {
            return !key.constants.isEmpty()
                    && value.inputs.values().stream().anyMatch(i -> i.isSimple() || i.isOfFunction());
        }
        return key.inputs.values().stream().allMatch(k -> k.isSimple() && !k.isOfFunction())
                && value.inputs.values().stream()
                        .anyMatch(v -> v.isSimple()
                                && !v.isOfFunction()
                                && key.inputs.values().stream()
                                        .noneMatch(k -> k.name().equals(v.name())
                                                || (k.base().equals(v.base()) && !k.isRequest())));
    }

    /// Whether the key is an object of the program that only got something made of the value, as in
    /// `Key.of(settingsOf(account))` for `account.getCurrency()`.
    private boolean isLeftOut(Method method, int key, int value, Way way) {
        var wanted = place(method, value, way, 0);
        var makers = flow.functions().origins(method, key);
        if (wanted == null || wanted.getter() == null || isOwnOrFixed(wanted) || makers.size() != 1) {
            return false;
        }
        var maker = makers.get(0);
        var isOfProgram = (maker.op() == Op.CALL_STATIC || maker.op() == Op.NEW)
                && flow.program().method(maker.symbol()) != null;
        return isOfProgram
                && maker.args().stream().map(a -> place(method, a, way, 0)).noneMatch(p -> p != null && p.isIn(wanted));
    }

    private boolean isOwnOrFixed(Place place) {
        return flow.functions().origins(place.method(), place.register()).stream()
                .anyMatch(o -> o.op() == Op.GET_FIELD || o.op() == Op.CONSTANT);
    }

    /// Where a value was before anything handed it on.
    ///
    /// @param calls how many calls of the way lie behind it
    /// @param getter what takes the value out of the object in the register, or null for the object itself
    private record Place(
            Method method,
            int register,
            int calls,
            @Nullable Instruction getter) {
        boolean isIn(Place other) {
            return method.key().equals(other.method().key()) && register == other.register();
        }
    }

    /// Null if it may be one of several.
    private @Nullable Place place(Method method, int register, Way way, int calls) {
        var passed = passed(method, register, way, calls);
        if (passed != Instruction.NONE) {
            return place(way.calls().get(calls).method(), passed, way, calls + 1);
        }
        if (method.code().stream().filter(i -> i.to() == register).count() > 1) {
            return null;
        }
        var index = CodeFlow.parameterIn(method, register);
        if (index >= 0) {
            return new Place(method, method.parameters().get(index), calls, null);
        }
        var origins = flow.functions().origins(method, register);
        if (origins.size() != 1) {
            return null;
        }
        var origin = origins.get(0);
        var isGetter = (origin.op() == Op.CALL || origin.op() == Op.GET_FIELD)
                && origin.args().size() == 1
                && origin.arg(0) != method.self();
        if (!isGetter) {
            return new Place(method, origin.to(), calls, null);
        }
        var base = place(method, origin.arg(0), way, calls);
        return base == null || base.getter() != null
                ? null
                : new Place(base.method(), base.register(), base.calls(), origin);
    }

    /// The parameter from outside, or the getter of one, that a register holds. Null if it is something else.
    private @Nullable Input input(Method method, int register, Way way, int calls) {
        var place = place(method, register, way, calls);
        if (place == null) {
            return null;
        }
        var owner = place.method();
        var index = owner.parameters().indexOf(place.register());
        // What a library passes to a function is not in the way, which goes on where the function is written.
        var isEnd = owner.isFunction() || (place.calls() == way.calls().size() && !way.isCut());
        if (index < 0 || !isEnd || place.register() == owner.self()) {
            return null;
        }
        var getter = place.getter();
        return new Input(
                owner.key() + "@" + index,
                getter == null ? "" : getter.symbol(),
                isSimple(getter == null ? flow.typeOf(owner, place.register()) : getter.type()),
                owner.isFunction(),
                flow.taint().holds(owner, place.register()));
    }

    private boolean isSimple(String type) {
        return SIMPLE.matcher(type).matches() || flow.program().isSubtype(type, "java.lang.Enum");
    }

    private Origin origin(Method method, int register, Way way) {
        var result = new Origin();
        collect(method, register, way, 0, result, new TreeSet<>());
        return result;
    }

    private void collect(Method method, int register, Way way, int calls, Origin result, Set<String> seen) {
        if (register == method.self() || !seen.add(calls + " " + method.key() + " " + register)) {
            return;
        }
        var input = input(method, register, way, calls);
        if (input != null) {
            result.inputs.put(input.name(), input);
            return;
        }
        var passed = passed(method, register, way, calls);
        if (passed != Instruction.NONE) {
            collect(way.calls().get(calls).method(), passed, way, calls + 1, result, seen);
            return;
        }
        var written = method.code().stream().filter(i -> i.to() == register).toList();
        // Which one of several it is depends on something that nobody follows here.
        result.isUnknown |= written.size() != 1;
        for (var i : written) {
            if (i.op() == Op.CONSTANT) {
                result.constants.add(i.symbol());
            } else if (i.op() == Op.GET_FIELD && i.args().isEmpty()) {
                var texts = flow.strings(method, i.to());
                result.constants.addAll(texts == null ? List.of(i.symbol()) : texts);
            } else if (i.op() == Op.GET_FIELD && i.arg(0) == method.self()) {
                result.fields.add(i.symbol());
            } else if (i.args().isEmpty() && !CREATIONS.contains(i.op()) && i.op() != Op.LAMBDA) {
                result.isUnknown = true;
            }
            i.args().forEach(a -> collect(method, a, way, calls, result, seen));
            if (CREATIONS.contains(i.op())) {
                filledWith(method, i.to()).forEach(a -> collect(method, a, way, calls, result, seen));
            }
        }
    }

    /// What the method puts into an array, a list or a builder that it has just made.
    private static List<Integer> filledWith(Method method, int created) {
        var copies = CodeFlow.copiesOf(method, created);
        return method.code().stream()
                .filter(i -> i.op() == Op.CALL || i.op() == Op.SET_ELEMENT || i.op() == Op.SET_FIELD)
                .filter(i -> i.args().size() > 1 && copies.contains(i.arg(0)))
                .flatMap(i -> i.args().stream().skip(1))
                .toList();
    }

    /// The ways to the method. A function counts as called where it is written.
    private void addWays(Method method, List<Caller> way, List<Way> result) {
        var callers = new ArrayList<Caller>(flow.program().callers(method));
        var outer = method.isFunction() && method.enclosing() != null
                ? flow.program().method(method.enclosing())
                : null;
        if (outer != null) {
            outer.code().stream()
                    .filter(i -> i.op() == Op.LAMBDA && i.symbol().equals(method.key()))
                    .forEach(i -> callers.add(new Caller(outer, i)));
        }
        // What methods pass to themselves or to each other came from another call.
        var isCalled = !callers.isEmpty();
        callers.removeIf(c -> c.method().key().equals(method.key())
                || way.stream().anyMatch(w -> w.method().key().equals(c.method().key())));
        if (isCalled && callers.isEmpty()) {
            return;
        }
        var isCut = way.size() == MAX_CALLS && !callers.isEmpty();
        if ((callers.isEmpty() || isCut) && result.size() < MAX_WAYS) {
            result.add(new Way(way, isCut));
        }
        for (var caller : isCut ? List.<Caller>of() : callers) {
            if (result.size() < MAX_WAYS) {
                addWays(
                        caller.method(),
                        Stream.concat(way.stream(), Stream.of(caller)).toList(),
                        result);
            }
        }
    }

    /// The register that the next call on the way, or the place where a function is written, gives for one of the
    /// method.
    private static int passed(Method method, int register, Way way, int calls) {
        if (calls == way.calls().size()) {
            return Instruction.NONE;
        }
        var call = way.calls().get(calls).call();
        if (call.op() == Op.LAMBDA) {
            var at = method.captured().indexOf(register);
            return at >= 0 && at < call.args().size() ? call.arg(at) : Instruction.NONE;
        }
        var index = CodeFlow.parameterIn(method, register);
        return index >= 0 ? call.argumentFor(index) : Instruction.NONE;
    }
}
