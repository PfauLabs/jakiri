package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ArrayAccessTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Label;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Span;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.NullType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import org.jspecify.annotations.Nullable;

/** Rewrites the statements and expressions of one method or function literal as {@link Instruction}s. */
final class MethodLowering {
    private static final String BOOLEAN = "boolean";
    private static final String INT = "int";

    private final FlowExtractor extractor;
    private final CompilationUnitTree cu;
    /** The classes around the code, the innermost first. */
    private final List<TypeElement> classes;

    private final @Nullable MethodLowering outer;
    private final String key;

    private final CodeEmitter out = new CodeEmitter();
    private final StatementLowering statements;
    private final PatternLowering patterns;
    private final Map<Element, Integer> registers = new HashMap<>();
    private final List<Method.Local> locals = new ArrayList<>();
    private final List<Integer> capturedRegisters = new ArrayList<>();
    private final List<Element> capturedElements = new ArrayList<>();
    private int thisRegister = Instruction.NONE;
    /** Whether the condition being lowered is that of an {@code assert}, which is meant to be always true. */
    private boolean isAssertion;

    MethodLowering(
            FlowExtractor extractor,
            CompilationUnitTree cu,
            List<TypeElement> classes,
            @Nullable MethodLowering outer,
            String key) {
        this.extractor = extractor;
        this.cu = cu;
        this.classes = classes;
        this.outer = outer;
        this.key = key;
        this.patterns = new PatternLowering(this, out);
        this.statements = new StatementLowering(this, extractor, out, patterns);
    }

    Method method(
            Method.MethodBuilder builder,
            ExecutableElement method,
            TreePath path,
            MethodTree node,
            boolean hasFieldInitializer) {
        var parameters = new ArrayList<Integer>();
        if (!method.getModifiers().contains(Modifier.STATIC)) {
            thisRegister = out.newRegister();
            parameters.add(thisRegister);
        }
        for (var parameter : method.getParameters()) {
            parameters.add(declare(parameter));
        }
        var body = node.getBody();
        if (body != null) {
            var isInitialized = !hasFieldInitializer || method.getKind() != ElementKind.CONSTRUCTOR;
            var bodyPath = new TreePath(path, body);
            for (var statement : body.getStatements()) {
                var isChained = !isInitialized && isConstructorCall(statement);
                if (!isInitialized && !isChained) {
                    initializeFields(node);
                    isInitialized = true;
                }
                statements.lower(new TreePath(bodyPath, statement));
                if (isChained) {
                    if (!isCallOf(statement, "this")) {
                        initializeFields(node);
                    }
                    isInitialized = true;
                }
            }
            if (!isInitialized) {
                initializeFields(node);
            }
        }
        return finish(builder.parameters(parameters), node, body != null);
    }

    private void initializeFields(Tree at) {
        var owner = extractor.typeName(classes.getFirst());
        out.put(
                Op.CALL_EXACT,
                List.of(thisRegister),
                FlowExtractor.fieldInitializerKey(owner),
                "void",
                owner,
                true,
                extractor.span(cu, at));
    }

    private static boolean isConstructorCall(Tree statement) {
        return isCallOf(statement, "this") || isCallOf(statement, "super");
    }

    private static boolean isCallOf(Tree statement, String name) {
        return statement instanceof ExpressionStatementTree expression
                && expression.getExpression() instanceof MethodInvocationTree call
                && AstTrees.simpleCallName(call).equals(name);
    }

    Method initializer(Method.MethodBuilder builder, List<TreePath> parts, boolean isStatic, ClassTree at) {
        var parameters = new ArrayList<Integer>();
        if (!isStatic) {
            thisRegister = out.newRegister();
            parameters.add(thisRegister);
        }
        for (var part : parts) {
            if (part.getLeaf() instanceof VariableTree field) {
                var value = value(new TreePath(part, field.getInitializer()));
                if (extractor.trees.getElement(part) instanceof VariableElement element) {
                    setField(element, isStatic ? null : thisRegister, value, span(field));
                }
            } else {
                statements.lower(part);
            }
        }
        return finish(builder.parameters(parameters), at, true);
    }

    private Method finish(Method.MethodBuilder builder, Tree at, boolean hasCode) {
        var span = span(at);
        return builder.self(thisRegister)
                .captured(capturedRegisters)
                .locals(locals)
                .code(hasCode ? out.code() : List.of())
                .regions(out.regions())
                .registers(out.registerCount())
                .start(span.start())
                .end(span.end())
                .build();
    }

    Span span(Tree tree) {
        return extractor.span(cu, tree);
    }

    int declare(VariableElement variable) {
        var register = out.newRegister();
        registers.put(variable, register);
        locals.add(
                new Method.Local(register, variable.getSimpleName().toString(), extractor.typeName(variable.asType())));
        return register;
    }

    @Nullable Element elementAt(TreePath path) {
        return extractor.trees.getElement(path);
    }

    String typeOf(TreePath path) {
        return extractor.typeName(extractor.trees.getTypeMirror(path));
    }

    // --- names

    /** The register of a local variable or parameter, which a function literal takes over from around it. */
    int local(VariableElement variable) {
        var known = registers.get(variable);
        if (known != null) {
            return known;
        }
        var register = declare(variable);
        // A local class uses the variables around it as well, but what they hold when its methods run is not known
        // here.
        capture(variable, register);
        return register;
    }

    private void capture(Element element, int register) {
        capturedElements.add(element);
        capturedRegisters.add(register);
    }

    /** The object that code in {@code type}, or in a class inside of it, means by {@code this}. */
    private int thisOf(TypeElement type) {
        var self = thisRegister();
        for (var i = 0; i < classes.size(); i++) {
            if (extractor.types.isSubtype(
                    extractor.types.erasure(classes.get(i).asType()), extractor.types.erasure(type.asType()))) {
                return i == 0
                        ? self
                        : out.put(
                                Op.GET_FIELD,
                                List.of(self),
                                extractor.typeName(classes.getFirst()) + "#this$" + i,
                                extractor.typeName(classes.get(i)),
                                "",
                                true,
                                Span.NOWHERE);
            }
        }
        return self;
    }

    private int thisRegister() {
        if (thisRegister == Instruction.NONE) {
            thisRegister = out.newRegister();
            capture(classes.getFirst(), thisRegister);
        }
        return thisRegister;
    }

    private int name(TreePath path, String name, @Nullable ExpressionTree qualifier) {
        var element = extractor.trees.getElement(path);
        var span = span(path.getLeaf());
        if (name.equals("this") || name.equals("super")) {
            return qualifier != null && element != null && element.getEnclosingElement() instanceof TypeElement type
                    ? thisOf(type)
                    : thisRegister();
        }
        if (name.equals("class") && qualifier != null) {
            return constant(typeOf(new TreePath(path, qualifier)), "java.lang.Class", span);
        }
        if (name.equals("length")
                && qualifier != null
                && extractor.trees.getTypeMirror(new TreePath(path, qualifier)) instanceof ArrayType) {
            return out.put(Op.LENGTH, List.of(value(new TreePath(path, qualifier))), "", INT, "", false, span);
        }
        if (!(element instanceof VariableElement variable)) {
            return out.put(Op.UNKNOWN, List.of(), "", "", "", false, span);
        }
        return isLocal(variable)
                ? local(variable)
                : getField(variable, receiver(path, variable, qualifier), typeOf(path), span);
    }

    static boolean isLocal(Element element) {
        return switch (element.getKind()) {
            case PARAMETER, LOCAL_VARIABLE, RESOURCE_VARIABLE, EXCEPTION_PARAMETER, BINDING_VARIABLE -> true;
            default -> false;
        };
    }

    /** The object that a member is taken from, or null for a static one. */
    private @Nullable Integer receiver(TreePath path, Element member, @Nullable ExpressionTree qualifier) {
        if (member.getModifiers().contains(Modifier.STATIC)) {
            if (qualifier != null
                    && !(extractor.trees.getElement(new TreePath(path, qualifier)) instanceof TypeElement)) {
                value(new TreePath(path, qualifier));
            }
            return null;
        }
        if (qualifier != null) {
            return value(new TreePath(path, qualifier));
        }
        return member.getEnclosingElement() instanceof TypeElement owner ? thisOf(owner) : thisRegister();
    }

    private int getField(VariableElement field, @Nullable Integer receiver, String type, Span span) {
        var value = field.getConstantValue();
        return out.put(
                Op.GET_FIELD,
                receiver == null ? List.of() : List.of(receiver),
                extractor.field(field),
                type,
                value == null ? "" : String.valueOf(value),
                false,
                span);
    }

    private void setField(VariableElement field, @Nullable Integer receiver, int value, Span span) {
        out.run(
                Op.SET_FIELD,
                receiver == null ? List.of(value) : List.of(receiver, value),
                extractor.field(field),
                extractor.typeName(field.asType()),
                span);
    }

    // --- expressions

    int constant(String symbol, String type, Span span) {
        return out.put(Op.CONSTANT, List.of(), symbol, type, "", false, span);
    }

    int value(TreePath parent, Tree tree) {
        return value(new TreePath(parent, tree));
    }

    int value(TreePath path) {
        var tree = path.getLeaf();
        var span = span(tree);
        return switch (tree) {
            case ParenthesizedTree it -> value(path, it.getExpression());
            case LiteralTree it -> constant(String.valueOf(it.getValue()), typeOf(path), span);
            case IdentifierTree it -> name(path, it.getName().toString(), null);
            case MemberSelectTree it -> name(path, it.getIdentifier().toString(), it.getExpression());
            case AssignmentTree it -> {
                var place = place(new TreePath(path, it.getVariable()));
                var value = value(path, it.getExpression());
                place.set(value, span);
                yield value;
            }
            case CompoundAssignmentTree it -> {
                var place = place(new TreePath(path, it.getVariable()));
                var old = place.get();
                var operator = operator(it.getKind());
                var result = out.put(
                        Op.BINARY,
                        List.of(old, value(path, it.getExpression())),
                        operator,
                        typeOf(path),
                        typeOf(path),
                        false,
                        span);
                place.set(result, span);
                yield result;
            }
            case UnaryTree it -> unary(path, it, span);
            case BinaryTree it -> binary(path, it, span);
            case InstanceOfTree ignored -> condition(path, span);
            case ConditionalExpressionTree it -> {
                var result = out.newRegister();
                var yes = new Label();
                var no = new Label();
                var end = new Label();
                condition(new TreePath(path, it.getCondition()), yes, no);
                out.bind(yes);
                out.move(result, value(path, it.getTrueExpression()), span(it.getTrueExpression()));
                out.jump(end);
                out.bind(no);
                out.move(result, value(path, it.getFalseExpression()), span(it.getFalseExpression()));
                out.bind(end);
                yield result;
            }
            case ArrayAccessTree it ->
                out.put(
                        Op.GET_ELEMENT,
                        List.of(value(path, it.getExpression()), value(path, it.getIndex())),
                        "",
                        typeOf(path),
                        "",
                        false,
                        span);
            case TypeCastTree it ->
                out.put(
                        Op.CAST,
                        List.of(value(path, it.getExpression())),
                        "",
                        typeOf(path),
                        typeOf(new TreePath(path, it.getExpression())),
                        false,
                        span);
            case MethodInvocationTree it -> call(path, it, span);
            case NewClassTree it -> newObject(path, it, span);
            case NewArrayTree it -> newArray(path, it, span);
            case LambdaExpressionTree it -> lambda(path, it, span);
            case MemberReferenceTree it -> methodReference(path, it, span);
            case SwitchExpressionTree it -> {
                var result = out.newRegister();
                statements.switchOver(path, it.getExpression(), it.getCases(), result);
                yield result;
            }
            default -> out.put(Op.UNKNOWN, List.of(), "", typeOf(path), "", false, span);
        };
    }

    /** A condition as a value: true on one way and false on the other. */
    private int condition(TreePath path, Span span) {
        var result = out.newRegister();
        var yes = new Label();
        var no = new Label();
        var end = new Label();
        condition(path, yes, no);
        out.bind(yes);
        out.constantTo(result, "true", BOOLEAN, span);
        out.jump(end);
        out.bind(no);
        out.constantTo(result, "false", BOOLEAN, span);
        out.bind(end);
        return result;
    }

    /** Goes to {@code yes} or to {@code no}, and has to be followed by one of them. */
    void condition(TreePath path, Label yes, Label no) {
        var tree = path.getLeaf();
        switch (tree) {
            case ParenthesizedTree it -> condition(new TreePath(path, it.getExpression()), yes, no);
            case UnaryTree it
            when it.getKind() == Tree.Kind.LOGICAL_COMPLEMENT ->
                condition(new TreePath(path, it.getExpression()), no, yes);
            case BinaryTree it
            when it.getKind() == Tree.Kind.CONDITIONAL_AND -> {
                var middle = new Label();
                condition(new TreePath(path, it.getLeftOperand()), middle, no);
                out.bind(middle);
                condition(new TreePath(path, it.getRightOperand()), yes, no);
            }
            case BinaryTree it
            when it.getKind() == Tree.Kind.CONDITIONAL_OR -> {
                var middle = new Label();
                condition(new TreePath(path, it.getLeftOperand()), yes, middle);
                out.bind(middle);
                condition(new TreePath(path, it.getRightOperand()), yes, no);
            }
            case InstanceOfTree it -> {
                var value = value(path, it.getExpression());
                var pattern = it.getPattern();
                if (pattern == null) {
                    out.jumpIf(isInstance(value, new TreePath(path, it.getType()), tree), yes, false, span(tree));
                    out.jump(no);
                } else {
                    patterns.match(new TreePath(path, pattern), value, yes, no, span(tree));
                }
            }
            case LiteralTree it
            when it.getKind() == Tree.Kind.BOOLEAN_LITERAL ->
                out.jump(it.getValue() instanceof Boolean b && b ? yes : no);
            default -> {
                out.jumpIf(value(path), yes, isAssertion, span(tree));
                out.jump(no);
            }
        }
    }

    /** The condition of an {@code assert}. */
    void assertion(TreePath path, Label holds, Label fails) {
        isAssertion = true;
        condition(path, holds, fails);
        isAssertion = false;
    }

    int isInstance(int value, TreePath type, Tree at) {
        return out.put(Op.IS_INSTANCE, List.of(value), "", typeOf(type), "", false, span(at));
    }

    private int unary(TreePath path, UnaryTree tree, Span span) {
        return switch (tree.getKind()) {
            case LOGICAL_COMPLEMENT -> condition(path, span);
            case UNARY_PLUS -> value(path, tree.getExpression());
            case UNARY_MINUS, BITWISE_COMPLEMENT ->
                out.put(
                        Op.UNARY,
                        List.of(value(path, tree.getExpression())),
                        tree.getKind() == Tree.Kind.UNARY_MINUS ? "-" : "~",
                        typeOf(path),
                        "",
                        false,
                        span);
            default -> {
                var place = place(new TreePath(path, tree.getExpression()));
                var old = out.newRegister();
                out.move(old, place.get(), span);
                var isIncrement =
                        tree.getKind() == Tree.Kind.PREFIX_INCREMENT || tree.getKind() == Tree.Kind.POSTFIX_INCREMENT;
                var type = typeOf(path);
                var one = constant("1", INT, Span.NOWHERE);
                var changed = out.put(Op.BINARY, List.of(old, one), isIncrement ? "+" : "-", type, type, true, span);
                place.set(changed, span);
                var isPostfix =
                        tree.getKind() == Tree.Kind.POSTFIX_INCREMENT || tree.getKind() == Tree.Kind.POSTFIX_DECREMENT;
                yield isPostfix ? old : changed;
            }
        };
    }

    private int binary(TreePath path, BinaryTree tree, Span span) {
        if (tree.getKind() == Tree.Kind.CONDITIONAL_AND || tree.getKind() == Tree.Kind.CONDITIONAL_OR) {
            return condition(path, span);
        }
        var left = new TreePath(path, tree.getLeftOperand());
        var right = new TreePath(path, tree.getRightOperand());
        return out.put(
                Op.BINARY,
                List.of(value(left), value(right)),
                operator(tree.getKind()),
                typeOf(path),
                operandType(extractor.trees.getTypeMirror(left), extractor.trees.getTypeMirror(right)),
                false,
                span);
    }

    /** The type in which two values are compared: that of a number if one of them is one. */
    private String operandType(@Nullable TypeMirror left, @Nullable TypeMirror right) {
        if (left instanceof PrimitiveType a && right instanceof PrimitiveType b) {
            return a.getKind().compareTo(b.getKind()) >= 0 ? extractor.typeName(a) : extractor.typeName(b);
        }
        return right instanceof PrimitiveType || left instanceof NullType
                ? extractor.typeName(right)
                : extractor.typeName(left);
    }

    private static String operator(Tree.Kind kind) {
        return switch (kind) {
            case MULTIPLY, MULTIPLY_ASSIGNMENT -> "*";
            case DIVIDE, DIVIDE_ASSIGNMENT -> "/";
            case REMAINDER, REMAINDER_ASSIGNMENT -> "%";
            case PLUS, PLUS_ASSIGNMENT -> "+";
            case MINUS, MINUS_ASSIGNMENT -> "-";
            case LEFT_SHIFT, LEFT_SHIFT_ASSIGNMENT -> "<<";
            case RIGHT_SHIFT, RIGHT_SHIFT_ASSIGNMENT -> ">>";
            case UNSIGNED_RIGHT_SHIFT, UNSIGNED_RIGHT_SHIFT_ASSIGNMENT -> ">>>";
            case AND, AND_ASSIGNMENT -> "&";
            case XOR, XOR_ASSIGNMENT -> "^";
            case OR, OR_ASSIGNMENT -> "|";
            case LESS_THAN -> "<";
            case GREATER_THAN -> ">";
            case LESS_THAN_EQUAL -> "<=";
            case GREATER_THAN_EQUAL -> ">=";
            case EQUAL_TO -> "==";
            case NOT_EQUAL_TO -> "!=";
            default -> kind.name();
        };
    }

    /** Something that can be assigned. Its parts are computed once, however often it is read or written. */
    private interface Place {
        int get();

        void set(int value, Span span);
    }

    private Place place(TreePath path) {
        var tree = path.getLeaf();
        var span = span(tree);
        if (tree instanceof ParenthesizedTree it) {
            return place(new TreePath(path, it.getExpression()));
        }
        if (tree instanceof ArrayAccessTree it) {
            var array = value(path, it.getExpression());
            var index = value(path, it.getIndex());
            var type = typeOf(path);
            return new Place() {
                @Override
                public int get() {
                    return out.put(Op.GET_ELEMENT, List.of(array, index), "", type, "", false, span);
                }

                @Override
                public void set(int value, Span at) {
                    out.run(Op.SET_ELEMENT, List.of(array, index, value), "", type, at);
                }
            };
        }
        if (!(extractor.trees.getElement(path) instanceof VariableElement variable)) {
            return new Place() {
                @Override
                public int get() {
                    return out.put(Op.UNKNOWN, List.of(), "", "", "", false, span);
                }

                @Override
                public void set(int value, Span at) {}
            };
        }
        if (isLocal(variable)) {
            var register = local(variable);
            return new Place() {
                @Override
                public int get() {
                    return register;
                }

                @Override
                public void set(int value, Span at) {
                    out.move(register, value, at);
                }
            };
        }
        var receiver = receiver(path, variable, tree instanceof MemberSelectTree ms ? ms.getExpression() : null);
        return new Place() {
            @Override
            public int get() {
                return getField(variable, receiver, typeOf(path), span);
            }

            @Override
            public void set(int value, Span at) {
                setField(variable, receiver, value, at);
            }
        };
    }

    // --- calls

    private int call(TreePath path, MethodInvocationTree tree, Span span) {
        var select = AstTrees.unwrapParensPath(new TreePath(path, tree.getMethodSelect()));
        if (!(extractor.trees.getElement(path) instanceof ExecutableElement method)) {
            tree.getArguments().forEach(argument -> value(path, argument));
            return out.put(Op.UNKNOWN, List.of(), "", typeOf(path), "", false, span);
        }
        var qualifier = select.getLeaf() instanceof MemberSelectTree ms ? ms.getExpression() : null;
        var isConstructorCall = method.getKind() == ElementKind.CONSTRUCTOR;
        var receiver = isConstructorCall ? Integer.valueOf(thisRegister()) : receiver(select, method, qualifier);
        var args = new ArrayList<Integer>();
        if (receiver != null) {
            args.add(receiver);
        }
        arguments(path, tree.getArguments(), method, args);
        var isSuper = qualifier != null && isSuper(qualifier);
        var isExact = isConstructorCall || isSuper || method.getModifiers().contains(Modifier.PRIVATE);
        var result = out.put(
                receiver == null ? Op.CALL_STATIC : isExact ? Op.CALL_EXACT : Op.CALL,
                args,
                extractor.callee(method),
                typeOf(path),
                qualifier == null || receiver == null ? "" : typeOf(new TreePath(select, qualifier)),
                false,
                span);
        throwChosenException(method, extractor.trees.getTypeMirror(select), span);
        return result;
    }

    /** What a method with {@code <X extends Throwable> ... throws X} throws is up to the call: {@code orElseThrow}. */
    private void throwChosenException(ExecutableElement method, @Nullable TypeMirror called, Span span) {
        if (!(called instanceof ExecutableType type)
                || method.getThrownTypes().stream().noneMatch(TypeVariable.class::isInstance)) {
            return;
        }
        for (var thrown : type.getThrownTypes()) {
            var name = extractor.typeName(thrown);
            var goesOn = new Label();
            out.jumpIf(out.put(Op.UNKNOWN, List.of(), "", BOOLEAN, "", true, span), goesOn, true, span);
            out.run(Op.THROW, List.of(out.put(Op.UNKNOWN, List.of(), "", name, "", true, span)), "", name, span);
            out.bind(goesOn);
        }
    }

    private static boolean isSuper(ExpressionTree qualifier) {
        return switch (qualifier) {
            case IdentifierTree it -> it.getName().contentEquals("super");
            case MemberSelectTree it -> it.getIdentifier().contentEquals("super");
            default -> false;
        };
    }

    private void arguments(
            TreePath path, List<? extends ExpressionTree> arguments, ExecutableElement method, List<Integer> args) {
        var parameters = method.getParameters();
        var fixed = method.isVarArgs() ? parameters.size() - 1 : parameters.size();
        for (var i = 0; i < Math.min(fixed, arguments.size()); i++) {
            args.add(value(path, arguments.get(i)));
        }
        if (!method.isVarArgs()) {
            return;
        }
        var arrayType = parameters.getLast().asType();
        if (arguments.size() == parameters.size()) {
            var last = new TreePath(path, arguments.getLast());
            if (isPassedAsArray(extractor.trees.getTypeMirror(last), arrayType)) {
                args.add(value(last));
                return;
            }
        }
        var rest = arguments.subList(fixed, arguments.size());
        args.add(array(path, rest, extractor.typeName(arrayType), true, span(path.getLeaf())));
    }

    private boolean isPassedAsArray(@Nullable TypeMirror argument, TypeMirror parameter) {
        if (argument instanceof ArrayType) {
            return extractor.types.isSubtype(extractor.types.erasure(argument), extractor.types.erasure(parameter));
        }
        return argument instanceof NullType;
    }

    private int array(
            TreePath path, List<? extends ExpressionTree> elements, String type, boolean isImplicit, Span span) {
        var size = constant(String.valueOf(elements.size()), INT, Span.NOWHERE);
        var array = out.put(Op.NEW_ARRAY, List.of(size), "", type, String.valueOf(elements.size()), isImplicit, span);
        for (var i = 0; i < elements.size(); i++) {
            var element = elements.get(i);
            var value = value(path, element);
            out.run(
                    Op.SET_ELEMENT,
                    List.of(array, constant(String.valueOf(i), INT, Span.NOWHERE), value),
                    "",
                    "",
                    span(element));
        }
        return array;
    }

    private int newArray(TreePath path, NewArrayTree tree, Span span) {
        var elements = tree.getInitializers();
        if (elements != null) {
            return array(path, elements, typeOf(path), false, span);
        }
        var sizes = tree.getDimensions().stream().map(size -> value(path, size)).toList();
        return out.put(Op.NEW_ARRAY, sizes, "", typeOf(path), "", false, span);
    }

    private int newObject(TreePath path, NewClassTree tree, Span span) {
        if (!(extractor.trees.getElement(path) instanceof ExecutableElement constructor)) {
            tree.getArguments().forEach(argument -> value(path, argument));
            return out.put(Op.UNKNOWN, List.of(), "", typeOf(path), "", false, span);
        }
        if (tree.getEnclosingExpression() != null) {
            value(path, tree.getEnclosingExpression());
        }
        var args = new ArrayList<Integer>();
        arguments(path, tree.getArguments(), constructor, args);
        var body = tree.getClassBody();
        var type = typeOf(path);
        if (body != null && extractor.trees.getElement(new TreePath(path, body)) instanceof TypeElement anonymous) {
            // Its constructor is not in the source and does what that of the superclass does.
            type = extractor.anonymousTypeName(anonymous, classes.getFirst(), span(body));
        }
        var object = out.put(Op.NEW, args, extractor.callee(constructor), type, "", false, span);
        if (body != null) {
            keepCaptured(new TreePath(path, body), object, type);
        }
        return object;
    }

    /** Shows the variables that a class without a name uses as what they are: hidden fields of its object. */
    private void keepCaptured(TreePath body, int object, String type) {
        var used = new LinkedHashSet<VariableElement>();
        new TreePathScanner<@Nullable Void, @Nullable Void>() {
            @Override
            public @Nullable Void visitIdentifier(IdentifierTree node, @Nullable Void unused) {
                if (extractor.trees.getElement(getCurrentPath()) instanceof VariableElement variable
                        && isLocal(variable)
                        && registers.containsKey(variable)) {
                    used.add(variable);
                }
                return null;
            }
        }.scan(body, null);
        for (var variable : used) {
            out.run(
                    Op.SET_FIELD,
                    List.of(object, local(variable)),
                    type + "#captured$" + variable.getSimpleName(),
                    "",
                    Span.NOWHERE);
        }
    }

    private int lambda(TreePath path, LambdaExpressionTree tree, Span span) {
        var function = key + "$lambda@" + span.start();
        var captured = extractor.capturedBy(function);
        if (captured == null) {
            var inner = new MethodLowering(extractor, cu, classes, this, function);
            inner.function(path, tree);
            captured = inner.capturedElements;
            // A `finally` is written once for each way out, but its functions only once.
            extractor.recordCaptured(function, captured);
        }
        var args = captured.stream()
                .map(e -> e instanceof VariableElement variable ? local(variable) : thisRegister())
                .toList();
        return out.put(Op.LAMBDA, args, function, typeOf(path), "", false, span);
    }

    private void function(TreePath path, LambdaExpressionTree tree) {
        var parameters = new ArrayList<Integer>();
        for (var parameter : tree.getParameters()) {
            var parameterPath = new TreePath(path, parameter);
            parameters.add(
                    extractor.trees.getElement(parameterPath) instanceof VariableElement variable
                            ? declare(variable)
                            : out.newRegister());
        }
        var body = new TreePath(path, tree.getBody());
        if (tree.getBody() instanceof BlockTree) {
            statements.lower(body);
        } else {
            out.run(Op.RETURN, List.of(value(body)), "", "", span(tree.getBody()));
        }
        extractor.add(finish(
                Method.builder()
                        .key(key)
                        .owner(extractor.typeName(classes.getFirst()))
                        .name("lambda")
                        .enclosing(outer == null ? null : outer.key)
                        .file(extractor.file())
                        .isFunction(true)
                        .lock("")
                        .returnType("")
                        .overrides(List.of())
                        .thrown(List.of())
                        .parameters(parameters),
                tree,
                true));
    }

    private int methodReference(TreePath path, MemberReferenceTree tree, Span span) {
        var qualifier = new TreePath(path, tree.getQualifierExpression());
        var isBound = !(extractor.trees.getElement(qualifier) instanceof TypeElement)
                && !(extractor.trees.getTypeMirror(qualifier) instanceof ExecutableType)
                && tree.getMode() == MemberReferenceTree.ReferenceMode.INVOKE
                && !(tree.getQualifierExpression() instanceof ArrayAccessTree
                        && extractor.trees.getElement(qualifier) == null);
        var args = isBound ? List.of(value(qualifier)) : List.<Integer>of();
        return extractor.trees.getElement(path) instanceof ExecutableElement method
                ? out.put(Op.METHOD_REFERENCE, args, extractor.callee(method), typeOf(path), "", false, span)
                : out.put(Op.UNKNOWN, List.of(), "", typeOf(path), "", false, span);
    }
}
