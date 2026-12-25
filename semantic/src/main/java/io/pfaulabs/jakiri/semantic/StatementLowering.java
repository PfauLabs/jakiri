package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssertTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Coverage;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Label;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Span;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Rewrites statements: which code runs after which, and what each way out of them has to run. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class StatementLowering {
    private static final String BOOLEAN = "boolean";
    private static final String INT = "int";
    private static final String THROWABLE = "java.lang.Throwable";

    /** What a jump out of a statement passes, the innermost last. */
    private sealed interface Scope permits Exit, Target {}

    /** Code that every way out has to run, such as a {@code finally}, and the handlers that do not cover it. */
    private record Exit(Coverage coverage, Runnable code) implements Scope {}

    /** Where {@code break} and {@code continue} go; {@code result} is the register of a switch expression. */
    private record Target(
            @Nullable String name, Label onBreak, @Nullable Label onContinue, int result) implements Scope {}

    private final MethodLowering code;
    private final FlowExtractor extractor;
    private final CodeEmitter out;
    private final PatternLowering patterns;
    private final List<Scope> scopes = new ArrayList<>();
    /** The name that the statement about to be lowered has. */
    private @Nullable String pendingLabel;

    private void statements(TreePath parent, List<? extends Tree> statements) {
        for (var statement : statements) {
            lower(new TreePath(parent, statement));
        }
    }

    private void lower(TreePath parent, Tree tree) {
        lower(new TreePath(parent, tree));
    }

    void lower(TreePath path) {
        var label = pendingLabel;
        pendingLabel = null;
        var tree = path.getLeaf();
        switch (tree) {
            case BlockTree it -> statements(path, it.getStatements());
            case ExpressionStatementTree it -> code.value(path, it.getExpression());
            case VariableTree it -> {
                if (extractor.trees.getElement(path) instanceof VariableElement variable) {
                    var initializer = it.getInitializer();
                    var value = initializer == null ? Instruction.NONE : code.value(path, initializer);
                    var register = code.declare(variable);
                    if (value != Instruction.NONE) {
                        out.move(register, value, code.span(tree));
                    }
                }
            }
            case IfTree it -> {
                var yes = new Label();
                var no = new Label();
                code.condition(new TreePath(path, it.getCondition()), yes, no);
                out.bind(yes);
                lower(path, it.getThenStatement());
                if (it.getElseStatement() == null) {
                    out.bind(no);
                } else {
                    var end = new Label();
                    out.jump(end);
                    out.bind(no);
                    lower(path, it.getElseStatement());
                    out.bind(end);
                }
            }
            case WhileLoopTree it ->
                loop(label, new TreePath(path, it.getCondition()), List.of(), path, it.getStatement());
            case ForLoopTree it -> {
                statements(path, it.getInitializer());
                var condition = it.getCondition();
                loop(
                        label,
                        condition == null ? null : new TreePath(path, condition),
                        it.getUpdate(),
                        path,
                        it.getStatement());
            }
            case DoWhileLoopTree it -> {
                var start = new Label();
                var test = new Label();
                var end = new Label();
                out.bind(start);
                scopes.add(new Target(label, end, test, Instruction.NONE));
                lower(path, it.getStatement());
                scopes.removeLast();
                out.bind(test);
                code.condition(new TreePath(path, it.getCondition()), start, end);
                out.bind(end);
            }
            case EnhancedForLoopTree it -> forEach(label, path, it);
            case LabeledStatementTree it -> {
                var name = it.getLabel().toString();
                var end = new Label();
                scopes.add(new Target(name, end, null, Instruction.NONE));
                pendingLabel = name;
                lower(path, it.getStatement());
                scopes.removeLast();
                out.bind(end);
            }
            case BreakTree it -> jump(it.getLabel(), false);
            case ContinueTree it -> jump(it.getLabel(), true);
            case YieldTree it -> yieldValue(new TreePath(path, it.getValue()));
            case ReturnTree it -> {
                var expression = it.getExpression();
                var result = expression == null ? List.<Integer>of() : List.of(code.value(path, expression));
                leaveTo(0, () -> out.run(Op.RETURN, result, "", "", code.span(tree)));
            }
            case ThrowTree it ->
                out.run(
                        Op.THROW,
                        List.of(code.value(path, it.getExpression())),
                        "",
                        code.typeOf(new TreePath(path, it.getExpression())),
                        code.span(tree));
            case SwitchTree it -> switchOver(path, it.getExpression(), it.getCases(), Instruction.NONE);
            case SynchronizedTree it -> {
                var lock = code.value(path, it.getExpression());
                out.run(Op.LOCK, List.of(lock), "", "", code.span(it.getExpression()));
                withExit(
                        () -> lower(path, it.getBlock()),
                        () -> out.run(Op.UNLOCK, List.of(lock), "", "", code.span(it.getExpression())));
            }
            case TryTree it -> tryStatement(path, it);
            case AssertTree it -> {
                var isOn = out.put(Op.UNKNOWN, List.of(), "", BOOLEAN, "", true, Span.NOWHERE);
                var on = new Label();
                var fails = new Label();
                var end = new Label();
                out.jumpIf(isOn, on, true, Span.NOWHERE);
                out.jump(end);
                out.bind(on);
                code.assertion(new TreePath(path, it.getCondition()), end, fails);
                out.bind(fails);
                if (it.getDetail() != null) {
                    code.value(path, it.getDetail());
                }
                var error = out.put(Op.UNKNOWN, List.of(), "", "java.lang.AssertionError", "", true, code.span(tree));
                out.run(Op.THROW, List.of(error), "assert", "java.lang.AssertionError", code.span(tree));
                out.bind(end);
            }
            default -> {
                // Classes are methods of their own, and an empty statement does nothing.
            }
        }
    }

    private void loop(
            @Nullable String label,
            @Nullable TreePath condition,
            List<? extends Tree> updates,
            TreePath path,
            Tree body) {
        var start = new Label();
        var enter = new Label();
        var next = new Label();
        var end = new Label();
        out.bind(start);
        if (condition != null) {
            code.condition(condition, enter, end);
        }
        out.bind(enter);
        scopes.add(new Target(label, end, next, Instruction.NONE));
        lower(path, body);
        scopes.removeLast();
        out.bind(next);
        statements(path, updates);
        out.jump(start);
        out.bind(end);
    }

    private void forEach(@Nullable String label, TreePath path, EnhancedForLoopTree tree) {
        var source = new TreePath(path, tree.getExpression());
        var span = code.span(tree.getExpression());
        var values = code.value(source);
        var isArray = extractor.trees.getTypeMirror(source) instanceof ArrayType;
        var state = out.newRegister();
        if (isArray) {
            out.constantTo(state, "0", INT, Span.NOWHERE);
        } else {
            out.move(
                    state,
                    out.put(
                            Op.CALL,
                            List.of(values),
                            "java.lang.Iterable#iterator()",
                            "java.util.Iterator",
                            code.typeOf(source),
                            true,
                            span),
                    Span.NOWHERE);
        }
        var start = new Label();
        var enter = new Label();
        var next = new Label();
        var end = new Label();
        out.bind(start);
        var hasNext = isArray
                ? out.put(
                        Op.BINARY,
                        List.of(state, out.put(Op.LENGTH, List.of(values), "", INT, "", true, span)),
                        "<",
                        BOOLEAN,
                        INT,
                        true,
                        span)
                : out.put(
                        Op.CALL,
                        List.of(state),
                        "java.util.Iterator#hasNext()",
                        BOOLEAN,
                        "java.util.Iterator",
                        true,
                        span);
        out.jumpIf(hasNext, enter, true, span);
        out.jump(end);
        out.bind(enter);
        var variable = new TreePath(path, tree.getVariable());
        var type = code.typeOf(variable);
        var element = isArray
                ? out.put(Op.GET_ELEMENT, List.of(values, state), "", type, "", true, span)
                : out.put(Op.CALL, List.of(state), "java.util.Iterator#next()", type, "java.util.Iterator", true, span);
        if (extractor.trees.getElement(variable) instanceof VariableElement declared) {
            out.move(code.declare(declared), element, code.span(tree.getVariable()));
        }
        scopes.add(new Target(label, end, next, Instruction.NONE));
        lower(path, tree.getStatement());
        scopes.removeLast();
        out.bind(next);
        if (isArray) {
            var one = code.constant("1", INT, Span.NOWHERE);
            out.move(state, out.put(Op.BINARY, List.of(state, one), "+", INT, INT, true, Span.NOWHERE), Span.NOWHERE);
        }
        out.jump(start);
        out.bind(end);
    }

    // --- ways out

    private void jump(@Nullable CharSequence name, boolean isContinue) {
        for (var i = scopes.size() - 1; i >= 0; i--) {
            if (scopes.get(i) instanceof Target target && isMeant(target, name)) {
                var goal = isContinue ? target.onContinue() : target.onBreak();
                if (goal != null) {
                    leaveTo(i, () -> out.jump(goal));
                    return;
                }
            }
        }
    }

    /** Whether a jump with this label, or without any, may leave the statement. */
    private static boolean isMeant(Target target, @Nullable CharSequence name) {
        if (target.result() != Instruction.NONE) {
            return false;
        }
        return name == null
                ? target.onContinue() != null || target.name() == null
                : name.toString().equals(target.name());
    }

    private void yieldValue(TreePath result) {
        for (var i = scopes.size() - 1; i >= 0; i--) {
            if (scopes.get(i) instanceof Target target && target.result() != Instruction.NONE) {
                out.move(target.result(), code.value(result), code.span(result.getLeaf()));
                leaveTo(i, () -> out.jump(target.onBreak()));
                return;
            }
        }
    }

    /** Runs what the scopes above {@code depth} have to run on the way out, and then {@code last}. */
    private void leaveTo(int depth, Runnable last) {
        var left = new ArrayList<Scope>();
        while (scopes.size() > depth) {
            var scope = scopes.removeLast();
            left.addFirst(scope);
            if (scope instanceof Exit exit) {
                exit.coverage().suspend();
                exit.code().run();
            }
        }
        last.run();
        for (var scope : left) {
            if (scope instanceof Exit exit) {
                exit.coverage().resume();
            }
        }
        scopes.addAll(left);
    }

    /** Runs {@code exit} after {@code body}, however the body ends. */
    private void withExit(Runnable body, Runnable exit) {
        var coverage = out.new Coverage();
        scopes.add(new Exit(coverage, exit));
        body.run();
        scopes.removeLast();
        var handler = new Label();
        coverage.handler(handler, List.of());
        coverage.close();
        exit.run();
        var end = new Label();
        out.jump(end);
        out.bind(handler);
        var exception = caught(List.of(), Span.NOWHERE);
        exit.run();
        out.run(Op.THROW, List.of(exception), "rethrow", THROWABLE, Span.NOWHERE);
        out.bind(end);
    }

    private int caught(List<String> types, Span span) {
        return out.put(
                Op.CATCH, List.of(), "", types.isEmpty() ? THROWABLE : types.getFirst(), "", types.isEmpty(), span);
    }

    private void tryStatement(TreePath path, TryTree tree) {
        var finallyBlock = tree.getFinallyBlock();
        if (finallyBlock == null) {
            withHandlers(path, tree);
        } else {
            withExit(() -> withHandlers(path, tree), () -> lower(path, finallyBlock));
        }
    }

    private void withHandlers(TreePath path, TryTree tree) {
        if (tree.getCatches().isEmpty()) {
            withResources(path, tree, 0);
            return;
        }
        var coverage = out.new Coverage();
        scopes.add(new Exit(coverage, () -> {}));
        withResources(path, tree, 0);
        scopes.removeLast();
        var end = new Label();
        var handlers = new ArrayList<Label>();
        for (var clause : tree.getCatches()) {
            var handler = new Label();
            handlers.add(handler);
            coverage.handler(handler, caughtTypes(new TreePath(new TreePath(path, clause), clause.getParameter())));
        }
        coverage.close();
        out.jump(end);
        for (var i = 0; i < handlers.size(); i++) {
            var clause = tree.getCatches().get(i);
            var clausePath = new TreePath(path, clause);
            var parameter = new TreePath(clausePath, clause.getParameter());
            out.bind(handlers.get(i));
            var exception = caught(caughtTypes(parameter), code.span(clause.getParameter()));
            if (extractor.trees.getElement(parameter) instanceof VariableElement variable) {
                out.move(code.declare(variable), exception, Span.NOWHERE);
            }
            lower(clausePath, clause.getBlock());
            out.jump(end);
        }
        out.bind(end);
    }

    private List<String> caughtTypes(TreePath parameter) {
        if (parameter.getLeaf() instanceof VariableTree variable && variable.getType() instanceof UnionTypeTree union) {
            var type = new TreePath(parameter, union);
            return union.getTypeAlternatives().stream()
                    .map(alternative -> code.typeOf(new TreePath(type, alternative)))
                    .toList();
        }
        return List.of(code.typeOf(parameter));
    }

    private void withResources(TreePath path, TryTree tree, int index) {
        if (index == tree.getResources().size()) {
            lower(path, tree.getBlock());
            return;
        }
        var resource = new TreePath(path, tree.getResources().get(index));
        int register;
        String type;
        if (resource.getLeaf() instanceof VariableTree
                && extractor.trees.getElement(resource) instanceof VariableElement variable) {
            lower(resource);
            register = code.local(variable);
            type = extractor.typeName(variable.asType());
        } else {
            register = code.value(resource);
            type = code.typeOf(resource);
        }
        var span = code.span(resource.getLeaf());
        var closer = extractor.closeMethod(extractor.trees.getTypeMirror(resource));
        withExit(
                () -> withResources(path, tree, index + 1),
                () -> out.put(Op.CALL, List.of(register), closer, "void", type, true, span));
    }

    void switchOver(TreePath path, ExpressionTree selector, List<? extends CaseTree> cases, int result) {
        var value = code.value(path, selector);
        var end = new Label();
        var bodies = patterns.dispatch(path, value, cases, end, result != Instruction.NONE);
        scopes.add(new Target(null, end, null, result));
        for (var i = 0; i < cases.size(); i++) {
            var each = cases.get(i);
            var casePath = new TreePath(path, each);
            out.bind(bodies.get(i));
            switch (each.getBody()) {
                case null -> statements(casePath, each.getStatements());
                case ExpressionTree body when result != Instruction.NONE -> yieldValue(new TreePath(casePath, body));
                case ExpressionTree body -> {
                    code.value(casePath, body);
                    out.jump(end);
                }
                case Tree body -> {
                    lower(casePath, body);
                    out.jump(end);
                }
            }
        }
        scopes.removeLast();
        out.bind(end);
    }
}
