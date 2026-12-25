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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

/// What the methods of the program do. Each analysis runs when a rule first asks for it.
public final class CodeFlow {
    private static final int MAX_LINES = 5;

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
