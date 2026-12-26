package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.TypeNames;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Finds the types of the objects in what a method returns, for one whose own type does not name them.
@RequiredArgsConstructor
final class ReturnedTypes {
    private static final int MAX_CALLS = 4;
    /// Calls whose result only has what the function makes of the elements.
    private static final Pattern MAPS = Pattern.compile("(?:map|flatMap|mapToObj|mapMulti)");

    /// `rows.size()` says nothing about what is in the rows.
    private static final Pattern NO_OBJECT = Pattern.compile("[a-z]+|java\\.lang\\.(?!Object|Iterable).*");

    private final Program program;
    private final Set<String> found = new TreeSet<>();
    private final Set<String> seen = new TreeSet<>();

    Set<String> in(String methodKey) {
        addReturned(program.flow().program().method(methodKey), 0);
        return found;
    }

    private void addReturned(@Nullable Method method, int calls) {
        if (method != null && calls <= MAX_CALLS && seen.add(method.key())) {
            method.code().stream()
                    .filter(i -> i.op() == Op.RETURN && !i.args().isEmpty())
                    .forEach(i -> add(method, i.arg(0), calls));
        }
    }

    /// Adds the types of the objects that a register holds, itself or in a list, a map or the like.
    private void add(Method method, int register, int calls) {
        if (!seen.add(method.key() + " " + register)) {
            return;
        }
        for (var i : method.code()) {
            if (i.to() != register) {
                continue;
            }
            switch (i.op()) {
                case MOVE, CAST -> add(method, i.arg(0), calls);
                case NEW -> {
                    found.add(i.type());
                    i.args().forEach(a -> add(method, a, calls));
                    CodeFlow.filledWith(method, register).forEach(a -> add(method, a, calls));
                    addFilledInFunctions(method, register, calls);
                }
                case NEW_ARRAY -> CodeFlow.filledWith(method, register).forEach(a -> add(method, a, calls));
                case LAMBDA -> addReturned(program.flow().program().method(i.symbol()), calls);
                case CALL, CALL_EXACT, CALL_STATIC, METHOD_REFERENCE -> addResult(method, i, calls);
                case GET_FIELD -> {
                    var field = program.declsByKey.get(i.symbol());
                    if (field != null) {
                        TypeNames.collectTypeNames(field.decl().fieldType(), found::add);
                    }
                }
                default -> {}
            }
        }
    }

    /// `names.forEach(name -> items.add(new Item(name)))`
    private void addFilledInFunctions(Method method, int created, int calls) {
        var copies = CodeFlow.copiesOf(method, created);
        for (var i : method.code()) {
            var function = i.op() == Op.LAMBDA ? program.flow().program().method(i.symbol()) : null;
            for (var at = 0; function != null && at < i.args().size(); at++) {
                if (copies.contains(i.arg(at))) {
                    CodeFlow.filledWith(function, function.captured().get(at)).forEach(a -> add(function, a, calls));
                }
            }
        }
    }

    private void addResult(Method method, Instruction call, int calls) {
        if (call.symbol().contains("#<init>(")) {
            found.add(call.symbol().substring(0, call.symbol().indexOf('#')));
            return;
        }
        var declared = program.declsByKey.get(call.symbol());
        if (declared != null) {
            TypeNames.collectTypeNames(declared.decl().returnType(), found::add);
            addReturned(program.flow().program().method(call.symbol()), calls + 1);
        } else if (call.isCall()
                && !NO_OBJECT.matcher(call.type()).matches()
                // `row.name()` of a record only takes a part of it.
                && !program.declaresType(call.receiverType())) {
            call.args().stream()
                    .skip(MAPS.matcher(call.name()).matches() ? 1 : 0)
                    .forEach(a -> add(method, a, calls));
        }
    }
}
