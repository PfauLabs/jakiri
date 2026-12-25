package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports requests that get to a record by its number without a look at its owner, although others do look.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class MissingOwnerCheckRule {
    private static final int MAX_CALLS = 4;
    private static final Set<String> LOADS =
            Set.of("findById", "findOne", "getById", "getOne", "getReferenceById", "selectById", "selectByPrimaryKey");
    private static final Pattern OWNER = Pattern.compile(
            "(?i)(?:get|is)?(?:user|owner|creator|createdby|author|customer|member|account|tenant|organi[sz]ation)(?:id)?");
    private static final Set<String> COMPARES = Set.of("equals", "isEqual", "contains", "test");
    /// Methods and annotations whose names say that they decide who may do something.
    private static final Pattern PROTECTS = Pattern.compile(
            "(?i).*(?:access|allowed|authori[sz]|belongsto|can(?:read|edit|see|view|write)|check|ensure|forbid|guard|has(?:access|member|permission|right|role|user)|ismember"
                    + "|isown|isself|owned|permission|permit|protect|role|secur|validate|verify).*");

    private static final Pattern WEB =
            Pattern.compile("\\.web\\.bind\\.|\\.ws\\.rs\\.|\\.micronaut\\.http\\.|\\.messaging\\.handler\\.");
    /// Paths that a rule for the whole folder tends to protect.
    private static final Pattern CLOSED = Pattern.compile("(?i)admin|backoffice|internal");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, List<Load>> byStore = new TreeMap<>();

    /// A record that a method loads by its number.
    ///
    /// @param owner the call that asks the record for its owner to compare it, or null
    private record Load(
            Method method, Instruction call, @Nullable Instruction owner, boolean isChange) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new MissingOwnerCheckRule(program.flow(), rule);
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                if (check.isLoad(i)) {
                    check.byStore
                            .computeIfAbsent(i.receiverType(), k -> new ArrayList<>())
                            .add(check.load(method, i));
                }
            }
        }
        var findings = new ArrayList<Finding.Item>();
        for (var loads : check.byStore.values()) {
            var checked = loads.stream().filter(l -> l.owner() != null).toList();
            for (var load : loads) {
                // Anyone may read a post that only its author can change, so reading needs an example of its own.
                var examples =
                        load.isChange() || checked.stream().anyMatch(l -> !l.isChange()) ? checked : List.<Load>of();
                var methods =
                        examples.stream().map(l -> l.method().key()).distinct().count();
                var handler = load.owner() == null && methods > 1 && getsOut(load)
                        ? check.openTo(load.method(), load.call(), load.call().arg(1), 0)
                        : null;
                if (handler != null) {
                    findings.add(check.finding(load, checked, handler));
                }
            }
        }
        return findings;
    }

    private boolean isLoad(Instruction i) {
        return i.op() == Op.CALL
                && LOADS.contains(i.name())
                && i.args().size() == 2
                && (flow.components()
                                .has(
                                        i.receiverType(),
                                        a -> a.fqName().equals("org.springframework.stereotype.Repository"))
                        || flow.program().supertypes(i.receiverType()).stream()
                                .anyMatch(t -> t.equals("org.springframework.data.repository.Repository")
                                        || t.equals("com.baomidou.mybatisplus.core.mapper.BaseMapper")));
    }

    private Load load(Method method, Instruction call) {
        var records = sameRecord(method, call.to());
        var owner = ownerCheck(method, records);
        for (var i : method.code()) {
            if (owner == null && records.contains(i.args().isEmpty() ? Instruction.NONE : i.arg(0))) {
                // `findById(id).filter(shelf -> shelf.getUserId().equals(user))`
                for (var function : flow.functions().givenTo(method, i)) {
                    var last = function.parameters().size() - 1;
                    if (owner == null && last >= 0) {
                        owner = ownerCheck(
                                function,
                                sameRecord(function, function.parameters().get(last)));
                    }
                }
            }
        }
        var isChange = method.code().stream()
                .anyMatch(i -> !flow.remote().wayToChange(method, i).isEmpty()
                        || (i.op() == Op.CALL && i.name().startsWith("set") && records.contains(i.arg(0))));
        return new Load(method, call, owner, isChange);
    }

    /// The registers that hold the record or an `Optional` with it.
    private static Set<Integer> sameRecord(Method method, int register) {
        return CodeFlow.copiesOf(
                method,
                register,
                i -> i.symbol().startsWith("java.util.Optional#")
                        && (i.name().startsWith("orElse")
                                || i.name().equals("get")
                                || i.name().equals("filter")));
    }

    /// The call that asks one of the records for its owner, if the answer is compared with something.
    private static @Nullable Instruction ownerCheck(Method method, Set<Integer> records) {
        for (var i : method.code()) {
            if (i.op() == Op.CALL
                    && i.args().size() == 1
                    && records.contains(i.arg(0))
                    && OWNER.matcher(i.name()).matches()) {
                var answers = Loop.dependents(method, i.to(), 0, method.code().size());
                var isCompared = method.code().stream()
                        .filter(o -> o.args().stream().anyMatch(answers::contains))
                        .anyMatch(o -> (o.isCall()
                                        && (COMPARES.contains(o.name())
                                                || PROTECTS.matcher(o.name()).matches()))
                                || (o.op() == Op.BINARY && Set.of("==", "!=").contains(o.symbol())));
                if (isCompared) {
                    return i;
                }
            }
        }
        return null;
    }

    /// Whether the caller gets to see the record, or to change it.
    private static boolean getsOut(Load load) {
        var method = load.method();
        var made = Loop.dependents(method, load.call().to(), 0, method.code().size());
        return load.isChange()
                || method.code().stream()
                        .anyMatch(i -> i.op() == Op.RETURN && i.args().stream().anyMatch(made::contains));
    }

    /// The handler whose request chooses the record, if nothing on the way there decides who may do that. Else null.
    private @Nullable Method openTo(Method method, Instruction call, int number, int depth) {
        if (depth > MAX_CALLS || isProtected(method, call)) {
            return null;
        }
        var register = number;
        var origin = flow.onlyOrigin(method, register);
        if (origin != null && origin.op() == Op.CALL && origin.args().size() == 1) {
            // `request.getShelfId()`
            register = origin.arg(0);
        }
        var parameter = CodeFlow.parameterIn(method, register);
        if (parameter < (method.hasReceiver() ? 1 : 0)) {
            return null;
        }
        var declaration = flow.components().declaration(method.key());
        if (declaration != null && Components.isHandler(declaration)) {
            return isForEveryone(declaration) ? method : null;
        }
        for (var caller : flow.program().callers(method)) {
            var argument = caller.call().argumentFor(parameter);
            var isChecked = caller.call().to() != Instruction.NONE
                    && ownerCheck(
                                    caller.method(),
                                    sameRecord(caller.method(), caller.call().to()))
                            != null;
            var handler = argument == Instruction.NONE || isChecked
                    ? null
                    : openTo(caller.method(), caller.call(), argument, depth + 1);
            if (handler != null) {
                return handler;
            }
        }
        return null;
    }

    /// Whether a browser gets to the handler, and not only administrators or other parts of the program.
    private boolean isForEveryone(DeclFact handler) {
        var owner = handler.ownerKey() == null ? null : flow.components().declaration(handler.ownerKey());
        var paths = Stream.concat(
                        handler.annotations().stream(), owner == null ? Stream.empty() : owner.annotations().stream())
                .filter(a -> WEB.matcher(a.fqName()).find())
                .toList();
        return handler.annotations().stream().anyMatch(paths::contains)
                && paths.stream()
                        .flatMap(a -> Stream.concat(a.stringArgs().stream(), a.settings().stream()))
                        .noneMatch(p -> CLOSED.matcher(p).find())
                && (owner == null || !CLOSED.matcher(owner.name()).find());
    }

    private boolean isProtected(Method method, Instruction call) {
        return Stream.of(method.key(), method.owner())
                        .anyMatch(d -> flow.components()
                                .has(d, a -> PROTECTS.matcher(a.simpleName()).matches()))
                || method.code().stream()
                        .anyMatch(i -> i.isCall()
                                && !i.equals(call)
                                && !i.symbol().startsWith("java.")
                                && PROTECTS.matcher(i.name()).matches());
    }

    private Finding.Item finding(Load load, List<Load> checked, Method handler) {
        var example = checked.stream()
                .filter(l -> l.isChange() == load.isChange())
                .findFirst()
                .orElse(checked.get(0));
        var owner = example.owner() == null ? example.call() : example.owner();
        var others = checked.stream().map(l -> l.method().key()).distinct().count() - 1;
        var type = Program.simpleName(Keys.owner(owner.symbol()));
        return Finding.Item.builder()
                .rule(rule)
                .key(load.method().key() + "#" + load.call().symbol())
                .message("anyone can " + (load.isChange() ? "change" : "read") + " every `" + type
                        + "` here by its number, since nothing looks at the owner")
                .pos(flow.posOf(load.method(), load.call()))
                .evidence(List.of(
                        "the number comes from the request to `" + flow.nameOf(handler) + "`" + flow.at(handler),
                        "`" + flow.nameOf(example.method()) + "` compares " + flow.callName(owner)
                                + flow.at(example.method(), owner)
                                + ", and " + others + " more " + (others == 1 ? "does" : "do") + " too"))
                .fix(
                        "compare the owner with the user who is logged in, or load the record with both: `findByIdAndUserId`")
                .legitIf("everyone may see these, or a filter in front decides — suppress with `" + rule.suppression()
                        + "`")
                .build();
    }
}
