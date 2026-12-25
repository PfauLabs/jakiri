package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.FlowProgram.Caller;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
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
    private static final Pattern SIMPLE = Pattern.compile("[a-z]+|java\\.lang\\.(?:String|Integer|Long|Short|Byte"
            + "|Character|Boolean|Double|Float)|java\\.(?:time|math)\\..*|java\\.util\\.(?:UUID|Locale)");
    /// The names of what tells one object from the others.
    private static final Pattern IDENTITY = Pattern.compile("id|key|name|\\w*(?:Id|Key|Uuid|UUID|Name)");
    private static final Set<Op> TESTS = Set.of(Op.BINARY, Op.CALL, Op.CALL_STATIC);
    private static final int MAX_CALLS = 4;
    private static final int MAX_WAYS = 64;
    private static final int MAX_DEPTH = 8;

    private final CodeFlow flow;

    /// @param parameter the register of the parameter that the key leaves out
    /// @param from a call that passes a value which the key says nothing about
    record Missing(Method method, Instruction lookup, int parameter, Caller from) {}

    /// Where a value comes from, in words that are the same only for the same value.
    ///
    /// @param name the method or field that it comes from
    /// @param isSimple whether it is a text, a number or the like
    /// @param isFixed whether it is the same each time
    /// @param isOwn whether it is a field of the object itself, such as a client or a repository
    private record Origin(
            String text, String name, boolean isSimple, boolean isFixed, boolean isOwn, List<Origin> parts) {
        boolean contains(Origin other) {
            return text.contains(other.text());
        }

        Stream<Origin> all() {
            return Stream.concat(Stream.of(this), parts.stream().flatMap(Origin::all));
        }
    }

    List<Missing> find() {
        var result = new ArrayList<Missing>();
        for (var method : flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL && LOOKUP.matcher(i.symbol()).matches() && isOwnField(method, i.arg(0))) {
                    addMissing(method, i, result);
                }
            }
        }
        return result;
    }

    /// Only a map that stays with the object can hand a value to the next caller.
    private boolean isOwnField(Method method, int map) {
        var origins = flow.functions().origins(method, map);
        return !origins.isEmpty() && origins.stream().allMatch(o -> isOwnField(method, o));
    }

    private static boolean isOwnField(Method method, Instruction i) {
        return i.op() == Op.GET_FIELD && (i.args().isEmpty() || i.arg(0) == method.self());
    }

    private void addMissing(Method method, Instruction lookup, List<Missing> result) {
        for (var function : flow.functions().origins(method, lookup.arg(2))) {
            var code = function.op() == Op.LAMBDA ? flow.program().method(function.symbol()) : null;
            for (var at = 0; code != null && at < function.args().size(); at++) {
                var index = CodeFlow.parameterIn(method, function.arg(at));
                if (index < (method.hasReceiver() ? 1 : 0)) {
                    continue;
                }
                var parameter = method.parameters().get(index);
                if (!madeOf(method, parameter).contains(lookup.arg(1))
                        && isInResult(code, code.captured().get(at))
                        && !isCompared(method, parameter)) {
                    var from = callWithAnyValue(method, lookup.arg(1), parameter);
                    if (from != null) {
                        result.add(new Missing(method, lookup, parameter, from));
                    }
                }
            }
        }
    }

    private static boolean isInResult(Method code, int register) {
        var made = madeOf(code, register);
        return code.code().stream()
                .anyMatch(i -> i.op() == Op.RETURN && !i.args().isEmpty() && made.contains(i.arg(0)));
    }

    /// Whether the method looks at the value first, as in `if (currency.equals("EUR"))`. A check for null does not
    /// count.
    private boolean isCompared(Method method, int parameter) {
        var copies = CodeFlow.copiesOf(method, parameter);
        return method.code().stream()
                .filter(i -> TESTS.contains(i.op()) && i.args().stream().anyMatch(copies::contains))
                .filter(i ->
                        Set.of("==", "!=", "equals", "equalsIgnoreCase").contains(i.isCall() ? i.name() : i.symbol()))
                .anyMatch(i -> i.args().stream().noneMatch(a -> flow.isNull(method, a)));
    }

    private static Set<Integer> madeOf(Method method, int register) {
        return CodeFlow.madeOf(method, List.of(register));
    }

    /// The first call that passes a value which does not follow from the key. Null if each of them passes what
    /// belongs to the key, or the same thing every time.
    private @Nullable Caller callWithAnyValue(Method method, int key, int parameter) {
        var ways = new ArrayList<List<Caller>>();
        addWays(method, List.of(), ways);
        var isWhole = CodeFlow.parameterIn(method, key) >= 0;
        var fixed = new TreeMap<String, String>();
        Caller found = null;
        for (var way : ways) {
            var value = origin(method, parameter, way, 0);
            if (value.isOwn()) {
                return null;
            }
            var used = parametersIn(method, key).stream()
                    .map(p -> origin(method, p, way, 0))
                    .toList();
            if (value.isFixed()) {
                var before = fixed.putIfAbsent(used.toString(), value.text());
                if (found == null && before != null && !before.equals(value.text())) {
                    found = way.get(0);
                }
            } else if (found == null && !way.isEmpty() && !follows(value, used, isWhole)) {
                found = way.get(0);
            }
        }
        return found;
    }

    /// Whether the key says what the value is: the settings of `account` for the key `account.getId()`.
    private static boolean follows(Origin value, List<Origin> used, boolean isWhole) {
        var isMadeAlike = value.parts().stream()
                .flatMap(Origin::all)
                .anyMatch(o -> used.stream()
                        .anyMatch(u -> !u.name().isEmpty() && u.name().equals(o.name())));
        if (isMadeAlike || used.stream().anyMatch(value::contains)) {
            return true;
        }
        if (!isWhole) {
            return false;
        }
        var telling = value.all().filter(o -> o.isSimple() || isIdentity(o)).toList();
        return used.stream()
                .anyMatch(u -> telling.stream().anyMatch(u::contains)
                        || (isIdentity(u) && u.parts().stream().anyMatch(value::contains)));
    }

    private static boolean isIdentity(Origin origin) {
        return IDENTITY.matcher(origin.name()).matches();
    }

    /// The parameters that a value is made of.
    private static List<Integer> parametersIn(Method method, int register) {
        return method.parameters().stream()
                .filter(p -> p != method.self() && madeOf(method, p).contains(register))
                .toList();
    }

    /// The ways to the method, the nearest call first. A function counts as called where it is written.
    private void addWays(Method method, List<Caller> way, List<List<Caller>> result) {
        var next = new ArrayList<Caller>(way.size() < MAX_CALLS ? flow.program().callers(method) : List.of());
        var outer = method.isFunction() && method.enclosing() != null
                ? flow.program().method(method.enclosing())
                : null;
        if (outer != null && way.size() < MAX_CALLS) {
            outer.code().stream()
                    .filter(i -> i.op() == Op.LAMBDA && i.symbol().equals(method.key()))
                    .forEach(i -> next.add(new Caller(outer, i)));
        }
        if (next.isEmpty() && result.size() < MAX_WAYS) {
            result.add(way);
        }
        for (var caller : next) {
            if (result.size() < MAX_WAYS) {
                addWays(
                        caller.method(),
                        Stream.concat(way.stream(), Stream.of(caller)).toList(),
                        result);
            }
        }
    }

    private Origin origin(Method method, int register, List<Caller> way, int depth) {
        var type = flow.typeOf(method, register);
        var isSimple = SIMPLE.matcher(type).matches() || flow.program().isSubtype(type, "java.lang.Enum");
        var given = way.isEmpty() ? Instruction.NONE : given(method, register, way.get(0));
        if (given != Instruction.NONE && depth < MAX_DEPTH) {
            return origin(way.get(0).method(), given, way.subList(1, way.size()), depth + 1);
        }
        var origins = flow.functions().origins(method, register);
        if (origins.isEmpty() || depth >= MAX_DEPTH) {
            var index = CodeFlow.parameterIn(method, register);
            // An object that nobody in the program passes may be a part of the application, such as a client.
            return new Origin(
                    method.key() + "@" + (index >= 0 ? method.parameters().get(index) : register),
                    "",
                    isSimple,
                    false,
                    !isSimple && !method.isFunction() && index >= 0,
                    List.of());
        }
        var found = origins.stream()
                .map(i -> origin(method, i, isSimple, way, depth))
                .toList();
        return found.size() == 1
                ? found.get(0)
                : new Origin(
                        found.stream().map(Origin::text).toList().toString(),
                        "",
                        isSimple,
                        false,
                        found.stream().anyMatch(Origin::isOwn),
                        found);
    }

    private Origin origin(Method method, Instruction i, boolean isSimple, List<Caller> way, int depth) {
        var parts = i.args().stream()
                .filter(a -> a != method.self())
                .map(a -> origin(method, a, way, depth + 1))
                .toList();
        var isFunction = i.op() == Op.LAMBDA || i.op() == Op.METHOD_REFERENCE;
        return new Origin(
                i.symbol() + "("
                        + String.join(", ", parts.stream().map(Origin::text).toList()) + ")",
                i.op() == Op.CONSTANT ? "" : i.name(),
                isSimple,
                i.op() == Op.CONSTANT
                        || (i.op() == Op.GET_FIELD && i.args().isEmpty())
                        || (isFunction && parts.stream().allMatch(p -> p.isFixed() || p.isOwn())),
                i.op() == Op.GET_FIELD && !i.args().isEmpty() && i.arg(0) == method.self(),
                parts);
    }

    /// The register that a call, or the place where a function is written, gives for one of the method.
    private static int given(Method method, int register, Caller caller) {
        if (caller.call().op() == Op.LAMBDA) {
            var at = method.captured().indexOf(register);
            return at >= 0 && at < caller.call().args().size() ? caller.call().arg(at) : Instruction.NONE;
        }
        var index = CodeFlow.parameterIn(method, register);
        return index >= 0 ? caller.call().argumentFor(index) : Instruction.NONE;
    }
}
