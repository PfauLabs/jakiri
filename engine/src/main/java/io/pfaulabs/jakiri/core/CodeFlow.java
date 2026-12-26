package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.flow.CodeUnit;
import io.pfaulabs.deslop.jvm.flow.Effects;
import io.pfaulabs.deslop.jvm.flow.Exceptions;
import io.pfaulabs.deslop.jvm.flow.FlowProgram;
import io.pfaulabs.deslop.jvm.flow.Functions;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Locks;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Recursion;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.deslop.jvm.flow.Resources;
import io.pfaulabs.deslop.jvm.flow.Summaries;
import io.pfaulabs.deslop.jvm.flow.Taint;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

/// What the methods of the program do. Each analysis runs when a rule first asks for it.
public final class CodeFlow {
    private static final int MAX_LINES = 5;
    private static final int MAX_TEXT_CALLS = 3;

    private final Program whole;

    @Getter
    @Accessors(fluent = true)
    private final FlowProgram program;

    @Getter
    @Accessors(fluent = true)
    private final Functions functions;

    private @Nullable Exceptions exceptions;
    private @Nullable Summaries summaries;
    private @Nullable Effects effects;
    private @Nullable Resources resources;
    private @Nullable Locks locks;
    private Taint.@Nullable Result taint;
    private @Nullable Recursion recursion;
    private @Nullable Components components;
    private @Nullable Remote remote;

    CodeFlow(Program program) {
        this.whole = program;
        this.program = FlowProgram.of(
                program.facts.units().stream()
                        .filter(u -> !u.isTest())
                        .map(UnitFacts::flow)
                        .filter(u -> !u.equals(CodeUnit.EMPTY))
                        .toList(),
                key -> isOverridableOutside(program, key));
        this.functions = new Functions(this.program);
    }

    /// Whether the users of a library may implement the method.
    private static boolean isOverridableOutside(Program program, String key) {
        var method = program.declsByKey.get(key);
        if (method == null || method.decl().isFinal() || method.decl().ownerKey() == null) {
            return false;
        }
        var owner = program.declsByKey.get(method.decl().ownerKey());
        return owner != null
                && !owner.decl().isFinal()
                && !owner.decl().isSealed()
                && program.isExternalApi(owner)
                && program.isExternalApi(method);
    }

    public Exceptions exceptions() {
        if (exceptions == null) {
            exceptions = new Exceptions(program, functions);
        }
        return exceptions;
    }

    public Locks locks() {
        if (locks == null) {
            locks = new Locks(program, functions);
        }
        return locks;
    }

    public Resources resources() {
        if (resources == null) {
            resources = new Resources(program, functions, exceptions());
        }
        return resources;
    }

    /// Where untrusted text ends up.
    public Taint.Result taint() {
        if (taint == null) {
            taint = new Taint(program, functions).follow(UntrustedText.sources(this));
        }
        return taint;
    }

    public Recursion recursion() {
        if (recursion == null) {
            recursion = new Recursion(program);
        }
        return recursion;
    }

    public Components components() {
        if (components == null) {
            components = new Components(whole, program, functions);
        }
        return components;
    }

    public Remote remote() {
        if (remote == null) {
            remote = new Remote(program, functions, components());
        }
        return remote;
    }

    public Effects effects() {
        if (effects == null) {
            effects = new Effects(program, functions);
        }
        return effects;
    }

    public Summaries summaries() {
        if (summaries == null) {
            summaries = new Summaries(program);
        }
        return summaries;
    }

    /// The methods with code that findings are worth something in, see [#isReportable].
    public List<Method> reportableMethods() {
        return program.methods().stream()
                .filter(m -> !m.code().isEmpty() && isReportable(m))
                .toList();
    }

    /// The instruction that a register gets its value from, or null if it may come from several.
    public @Nullable Instruction onlyOrigin(Method method, int register) {
        var origins = functions.origins(method, register);
        return origins.size() == 1 ? origins.get(0) : null;
    }

    /// The texts that a register holds: one, those of an array or a list, or those of the constant that it was read
    /// from. Null if any of them is not written out.
    public @Nullable List<String> strings(Method method, int register) {
        var origin = onlyOrigin(method, register);
        if (origin == null) {
            return null;
        }
        if (origin.op() == Op.CONSTANT) {
            return origin.type().equals("java.lang.String") ? List.of(origin.symbol()) : null;
        }
        if (origin.op() == Op.NEW_ARRAY) {
            return stringsOf(
                    method,
                    method.code().stream()
                            .filter(i -> i.op() == Op.SET_ELEMENT && i.arg(0) == origin.to())
                            .map(i -> i.arg(2))
                            .toList());
        }
        if (origin.op() == Op.CALL_STATIC && origin.symbol().startsWith("java.util.List#of(")) {
            return stringsOf(method, origin.args());
        }
        if (origin.op() == Op.GET_FIELD) {
            var info = program.field(origin.symbol());
            if (info != null
                    && info.isFinal()
                    && functions.writtenTo(origin.symbol()).size() == 1) {
                var writer = writersOf(origin.symbol()).get(0);
                return strings(writer.method(), written(writer.call()));
            }
        }
        return null;
    }

    /// A text that is written out somewhere and gets to a call, through constants and the parameters of methods.
    ///
    /// @param at the instruction with the text
    /// @param user the call that the text was given to where it is written
    public record Text(Method method, Instruction at, Instruction user, int depth) {
        public String value() {
            return at.symbol();
        }
    }

    /// All the texts that an argument of a call can be, as far as they are written out in code that people maintain.
    public List<Text> textsFor(Method method, Instruction call, int argument) {
        var found = new ArrayList<Text>();
        collectTexts(method, argument, call, 0, new TreeSet<>(), found);
        return found;
    }

    private void collectTexts(
            Method method, int register, Instruction user, int depth, Set<String> seen, List<Text> found) {
        if (depth > MAX_TEXT_CALLS || !seen.add(method.key() + " " + register)) {
            return;
        }
        for (var origin : functions.origins(method, register)) {
            if (origin.op() == Op.CONSTANT && origin.type().equals("java.lang.String")) {
                found.add(new Text(method, origin, user, depth));
            } else if (origin.op() == Op.GET_FIELD) {
                for (var writer : writersOf(origin.symbol())) {
                    collectTexts(writer.method(), written(writer.call()), user, depth + 1, seen, found);
                }
            }
        }
        var parameter = parameterIn(method, register);
        if (parameter >= 0) {
            for (var caller : program.callers(method)) {
                var argument = caller.call().argumentFor(parameter);
                if (argument != Instruction.NONE && isReportable(caller.method())) {
                    collectTexts(caller.method(), argument, caller.call(), depth + 1, seen, found);
                }
            }
        }
    }

    /// Whether the second instruction can run after the first one.
    public static boolean leadsTo(Method method, int from, int to) {
        return canReach(method, from, to, true);
    }

    /// Whether the second instruction can run after the first one within the same round of each loop.
    public static boolean leadsToInSameRound(Method method, int from, int to) {
        return canReach(method, from, to, false);
    }

    private static boolean canReach(Method method, int from, int to, boolean canRepeat) {
        var seen = new TreeSet<Integer>();
        var pending = new ArrayDeque<Integer>(List.of(from));
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (at >= method.code().size() || !seen.add(at)) {
                continue;
            }
            if (at == to) {
                return true;
            }
            var i = method.code().get(at);
            if (!Set.of(Op.JUMP, Op.RETURN, Op.THROW).contains(i.op())) {
                pending.add(at + 1);
            }
            // The way out of a loop goes over its start, so a jump back is fine on the way to what comes after it.
            if (i.target() != Instruction.NONE && (canRepeat || i.target() > at || to > at)) {
                pending.add(i.target());
            }
        }
        return false;
    }

    /// The registers that never hold null if these parameters do not: new objects, and copies of what is not null.
    public static Set<Integer> notNull(Method method, Set<Integer> parameters) {
        var writes = new TreeMap<Integer, List<Instruction>>();
        method.code().stream()
                .filter(i -> i.to() != Instruction.NONE)
                .forEach(i ->
                        writes.computeIfAbsent(i.to(), k -> new ArrayList<>()).add(i));
        var found = new TreeSet<Integer>();
        parameters.stream().filter(p -> !writes.containsKey(p)).forEach(found::add);
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var entry : writes.entrySet()) {
                if (!found.contains(entry.getKey())
                        && entry.getValue().stream()
                                .allMatch(i -> i.op() == Op.NEW
                                        || ((i.op() == Op.MOVE || i.op() == Op.CAST) && found.contains(i.arg(0))))) {
                    isChanged |= found.add(entry.getKey());
                }
            }
        }
        return found;
    }

    /// The instructions that can run if these registers do not hold null, by their index.
    public Set<Integer> reachableWith(Method method, Set<Integer> notNull) {
        var seen = new TreeSet<Integer>();
        var pending = new ArrayDeque<Integer>(List.of(0));
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (at >= method.code().size() || !seen.add(at)) {
                continue;
            }
            var i = method.code().get(at);
            var condition = i.op() == Op.JUMP_IF ? nullCheck(method, i.arg(0), notNull) : null;
            if (!Set.of(Op.JUMP, Op.RETURN, Op.THROW).contains(i.op()) && (condition == null || !condition)) {
                pending.add(at + 1);
            }
            if (i.target() != Instruction.NONE && (condition == null || condition)) {
                pending.add(i.target());
            }
            method.handlersAt(at).forEach(h -> pending.add(h.handler()));
        }
        return seen;
    }

    /// What `x == null` or `x != null` gives for a register that is not null. Null for any other condition.
    private @Nullable Boolean nullCheck(Method method, int condition, Set<Integer> notNull) {
        var origin = onlyOrigin(method, condition);
        if (origin == null) {
            return null;
        }
        var isCheck = origin.op() == Op.BINARY
                && Set.of("==", "!=").contains(origin.symbol())
                && origin.args().stream().anyMatch(notNull::contains)
                && origin.args().stream().anyMatch(a -> isNull(method, a));
        return isCheck ? origin.symbol().equals("!=") : null;
    }

    /// The registers that hold the same object as this one, under the names of other variables or as another type.
    public static Set<Integer> copiesOf(Method method, int register) {
        return copiesOf(method, register, i -> false);
    }

    /// @param handsOn whether a call returns the object that it is called on, or one that stands for it
    public static Set<Integer> copiesOf(Method method, int register, Predicate<Instruction> handsOn) {
        var found = new TreeSet<Integer>(Set.of(register));
        spread(
                method,
                found,
                i -> i.op() == Op.MOVE
                        || i.op() == Op.CAST
                        || (i.op() == Op.CALL && found.contains(i.arg(0)) && handsOn.test(i)));
        return found;
    }

    /// The registers whose values something made of these, or that hold an object which the method has just made and
    /// filled with them.
    public static Set<Integer> madeOf(Method method, Collection<Integer> registers) {
        return madeOf(method, registers, i -> true);
    }

    /// @param handsOn whether the result of an instruction still counts
    public static Set<Integer> madeOf(Method method, Collection<Integer> registers, Predicate<Instruction> handsOn) {
        var found = new TreeSet<Integer>(registers);
        if (found.isEmpty()) {
            return found;
        }
        var created = method.code().stream()
                .filter(i -> i.op() == Op.NEW || i.op() == Op.NEW_ARRAY)
                .map(Instruction::to)
                .collect(Collectors.toCollection(TreeSet::new));
        spread(method, created, i -> i.op() == Op.MOVE || i.op() == Op.CAST);
        for (var size = 0; size < found.size(); ) {
            size = found.size();
            spread(method, found, i -> handsOn.test(i) && !(isCheck(i) && !found.contains(i.arg(0))));
            for (var i : method.code()) {
                if (Set.of(Op.CALL, Op.SET_FIELD, Op.SET_ELEMENT).contains(i.op())
                        && created.contains(i.arg(0))
                        && i.args().stream().anyMatch(found::contains)) {
                    found.add(i.arg(0));
                }
            }
        }
        return found;
    }

    /// Adds the results of the instructions that use one of the registers, until there are no more.
    private static void spread(Method method, Set<Integer> registers, Predicate<Instruction> handsOn) {
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var i : method.code()) {
                if (i.to() != Instruction.NONE
                        && !registers.contains(i.to())
                        && i.args().stream().anyMatch(registers::contains)
                        && handsOn.test(i)) {
                    isChanged |= registers.add(i.to());
                }
            }
        }
    }

    /// Whether a call returns its first argument or fails with a message made of the others.
    private static boolean isCheck(Instruction i) {
        return i.isCall()
                && Set.of("orElseThrow", "requireNonNull", "checkNotNull").contains(i.name());
    }

    /// What the method puts into an array, a list or a builder that it has just made.
    public static List<Integer> filledWith(Method method, int created) {
        var copies = copiesOf(method, created);
        return method.code().stream()
                .filter(i -> i.op() == Op.CALL || i.op() == Op.SET_ELEMENT || i.op() == Op.SET_FIELD)
                .filter(i -> i.args().size() > 1 && copies.contains(i.arg(0)))
                .flatMap(i -> i.args().stream().skip(1))
                .toList();
    }

    /// The method, and those that lead to it in a few calls. A function counts as called where it is written.
    public List<Method> withCallers(Method method, int calls) {
        var found = new ArrayList<Method>(List.of(method));
        var latest = List.of(method);
        for (var depth = 0; depth < calls; depth++) {
            latest = latest.stream()
                    .flatMap(m -> {
                        var writer = m.enclosing() == null ? null : program.method(m.enclosing());
                        return Stream.concat(
                                Stream.ofNullable(writer),
                                program.callers(m).stream().map(c -> c.method()));
                    })
                    .distinct()
                    .toList();
            found.addAll(latest);
        }
        return found;
    }

    /// How a text got to the call that takes it, to go behind a sentence. Empty if it is written right there.
    public String through(Text text) {
        return text.depth() == 0 ? "" : " through " + callName(text.user());
    }

    /// The number of the parameter that a register holds, maybe under the name of a variable, or -1.
    public static int parameterIn(Method method, int register) {
        var at = method.parameters().indexOf(register);
        return at >= 0
                ? at
                : method.code().stream()
                        .filter(i -> i.to() == register && i.op() == Op.MOVE)
                        .mapToInt(i -> method.parameters().indexOf(i.arg(0)))
                        .max()
                        .orElse(-1);
    }

    /// The instructions that write a field, and the methods that they are in.
    public List<FlowProgram.Caller> writersOf(String field) {
        return program.methods().stream()
                .flatMap(m -> m.code().stream()
                        .filter(i -> i.op() == Op.SET_FIELD && i.symbol().equals(field))
                        .map(i -> new FlowProgram.Caller(m, i)))
                .toList();
    }

    /// The register whose value a [Op#SET_FIELD] writes.
    public static int written(Instruction write) {
        return write.arg(write.args().size() - 1);
    }

    private @Nullable List<String> stringsOf(Method method, List<Integer> registers) {
        var result = new ArrayList<String>();
        for (var register : registers) {
            var found = strings(method, register);
            if (found == null) {
                return null;
            }
            result.addAll(found);
        }
        return result;
    }

    /// Whether a register may hold the literal `null`.
    public boolean isNull(Method method, int register) {
        return functions.origins(method, register).stream()
                .anyMatch(i -> i.op() == Op.CONSTANT
                        && i.symbol().equals("null")
                        && !i.type().equals("java.lang.String"));
    }

    /// What the source calls the value in a register: a variable, a field or the method that returned it.
    public String valueName(Method method, int register) {
        for (var local : method.locals()) {
            if (local.register() == register) {
                return "`" + local.name() + "`";
            }
        }
        for (var origin : method.code()) {
            if (origin.to() == register) {
                return switch (origin.op()) {
                    case MOVE, CAST -> valueName(method, origin.arg(0));
                    case GET_FIELD -> "`" + Keys.member(origin.symbol()) + "`";
                    case CALL, CALL_EXACT, CALL_STATIC -> "`" + shortName(origin.symbol()) + "()`";
                    case LENGTH -> "the length";
                    default -> "this value";
                };
            }
        }
        return "this value";
    }

    /// The static type of the value in a register, or an empty string.
    public String typeOf(Method method, int register) {
        for (var local : method.locals()) {
            if (local.register() == register) {
                return local.type();
            }
        }
        for (var instruction : method.code()) {
            if (instruction.to() == register) {
                return instruction.type();
            }
        }
        return register == method.self() ? method.owner() : "";
    }

    public static boolean isMap(String methodKey) {
        return Keys.owner(methodKey).endsWith("Map");
    }

    /// The lower case name of a property: `name` for `name`, `getName`, `isName`, `setName` and `withName`.
    public static String propertyOf(String member) {
        return memberName(member).toLowerCase(Locale.ROOT);
    }

    /// `password` for `getPassword` and `password`.
    public static String memberName(String member) {
        for (var prefix : List.of("get", "set", "with", "is")) {
            if (Program.hasBeanPrefix(member, prefix)) {
                var start = prefix.length();
                return Character.toLowerCase(member.charAt(start)) + member.substring(start + 1);
            }
        }
        return member;
    }

    public String callName(Instruction call) {
        return "`" + shortName(call.symbol()) + "`";
    }

    /// Whether the program says that the method itself, not its class, is not to be used anymore.
    public boolean isDeprecated(String key) {
        var method = whole.declsByKey.get(key);
        return method != null
                && method.decl().annotations().stream().anyMatch(a -> a.fqName().equals("java.lang.Deprecated"));
    }

    /// Whether findings about the method are worth something: people wrote it, and not for tests.
    public boolean isReportable(Method method) {
        var file = whole.filesByPath.get(method.file());
        return file != null && !file.file().isGenerated() && Program.isProductionFile(file);
    }

    /// One line for each call on a way through the program.
    public List<String> describeCalls(List<FlowProgram.Caller> way) {
        return way.stream()
                .map(step -> "`" + nameOf(step.method()) + "` calls " + callName(step.call())
                        + at(step.method(), step.call()))
                .toList();
    }

    /// The place of an instruction in parentheses, to go behind a sentence.
    public String at(Method method, Instruction instruction) {
        return " (" + posOf(method, instruction).location() + ")";
    }

    /// The place of a method in parentheses.
    public String at(Method method) {
        return " (" + posOf(method, method.start(), method.end()).location() + ")";
    }

    public Pos posOf(Method method, Instruction instruction) {
        return posOf(method, instruction.start(), instruction.end());
    }

    public Pos posOf(Method method, int start, int end) {
        var file = whole.filesByPath.get(method.file());
        return file == null || start < 0
                ? new Pos(method.file(), 0, 0, 1, 1, 1, 1)
                : file.file().posOf(start, end);
    }

    /// How an exception gets out, one line for each method on its way.
    public List<String> describe(List<Exceptions.Step> path) {
        var lines = new ArrayList<String>();
        for (var step : path) {
            var escape = step.escape();
            var what = switch (escape.reason()) {
                case CALLED ->
                    "`" + nameOf(step.method()) + "` calls `"
                            + shortName(escape.at().symbol()) + "`";
                case LIBRARY ->
                    "`" + nameOf(step.method()) + "` calls `"
                            + shortName(escape.at().symbol()) + "`, which throws `" + Program.simpleName(escape.type())
                            + "`";
                case THROWN, TRANSLATED ->
                    "`" + nameOf(step.method()) + "` throws `" + Program.simpleName(escape.type()) + "`";
            };
            lines.add(what + at(step.method(), escape.at()));
        }
        if (lines.size() <= MAX_LINES) {
            return lines;
        }
        // The two ends say the most.
        var shown = new ArrayList<>(lines.subList(0, MAX_LINES - 2));
        shown.add("... " + (lines.size() - MAX_LINES + 1) + " more calls");
        shown.add(lines.getLast());
        return shown;
    }

    /// A method as people call it: `Store.cleanUp`.
    public String nameOf(Method method) {
        var around = method;
        while (around.isFunction() && around.enclosing() != null) {
            var enclosing = program.method(around.enclosing());
            if (enclosing == null) {
                break;
            }
            around = enclosing;
        }
        return shortName(around.key());
    }

    /// `Store.cleanUp` for the key of a method, and `Store` for that of a constructor.
    public static String shortName(String key) {
        var name = Keys.name(key);
        // A class without a name, or one in a method, goes by the class around it.
        var owner = Program.simpleName(Keys.owner(key).replaceAll("[#$].*", ""));
        return name.startsWith("<") ? owner : owner + "." + name;
    }
}
