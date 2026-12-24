package io.pfaulabs.jakiri.semantic;

import static io.pfaulabs.jakiri.semantic.CodeFact.NO_LOCAL;

import com.sun.source.tree.AssertTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EmptyStatementTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.CodeFact.Node;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.NoType;
import javax.lang.model.type.NullType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.UnionType;
import javax.lang.model.type.WildcardType;
import org.jspecify.annotations.Nullable;

/** Writes the body of a method as a {@link CodeFact}. */
final class CodeTreeBuilder {
    /** Methods with less code say too little to be compared. */
    private static final int MIN_NODES = 12;

    private static final int MAX_TYPE_DEPTH = 12;
    private static final Set<String> BOILERPLATE_METHODS = Set.of("equals", "hashCode", "toString", "compareTo");

    private final Trees trees;
    private final SourcePositions positions;
    private final SymbolKeys symbols;
    private final Function<TypeElement, @Nullable String> externalOriginResolver;

    CodeTreeBuilder(Trees trees, SymbolKeys symbols, Function<TypeElement, @Nullable String> externalOriginResolver) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = symbols;
        this.externalOriginResolver = externalOriginResolver;
    }

    @Nullable CodeFact build(MethodTree node, TreePath methodPath, ExecutableElement ee) {
        var body = node.getBody();
        if (body == null
                || body.getStatements().isEmpty()
                || BOILERPLATE_METHODS.contains(ee.getSimpleName().toString())) {
            return null;
        }
        var writer = new Writer(methodPath, body);
        writer.method(ee, body);
        return writer.nodes.size() < MIN_NODES
                ? null
                : new CodeFact(writer.header(ee), writer.nodes, resolveExternalOrigins(writer.referencedTypes));
    }

    private Map<String, String> resolveExternalOrigins(Set<TypeElement> referencedTypes) {
        var origins = new TreeMap<String, String>();
        for (var type : referencedTypes) {
            var origin = externalOriginResolver.apply(type);
            var name = type.getQualifiedName().toString();
            if (origin != null && !name.isEmpty()) {
                origins.put(name, origin);
            }
        }
        return origins;
    }

    private final class Writer extends TreeScanner<Void, Void> {
        private final List<Node> nodes = new ArrayList<>();
        private final Map<Element, Integer> locals = new HashMap<>();
        private final Map<Element, String> typeVars = new HashMap<>();
        private final Set<TypeElement> referencedTypes = new HashSet<>();
        private final List<String> jumpLabels = new ArrayList<>();
        /** The classes around the current node, the outermost first. */
        private final List<TypeElement> classes = new ArrayList<>();
        /** The place of the class of the method among them. */
        private int ownClass;

        private final CompilationUnitTree cu;
        private final long bodyStart;
        private final long bodyEnd;
        private StringBuilder out = new StringBuilder();
        private TreePath path;

        Writer(TreePath methodPath, BlockTree body) {
            this.path = methodPath;
            this.cu = methodPath.getCompilationUnit();
            this.bodyStart = positions.getStartPosition(cu, body);
            this.bodyEnd = positions.getEndPosition(cu, body);
        }

        void method(ExecutableElement ee, BlockTree body) {
            for (var around = ee.getEnclosingElement(); around != null; around = around.getEnclosingElement()) {
                if (around instanceof TypeElement type) {
                    classes.addFirst(type);
                }
            }
            ownClass = classes.size() - 1;
            var typeParams = ee.getTypeParameters();
            for (var i = 0; i < typeParams.size(); i++) {
                typeVars.put(typeParams.get(i), "T" + i);
            }
            node("METHOD", "", typeText(ee.getReturnType()), NO_LOCAL, body, () -> {
                for (var param : ee.getParameters()) {
                    var name = param.getSimpleName().toString();
                    node("PARAMETER", name, typeText(param.asType()), localId(param), body, () -> {});
                }
                AstTrees.scan(this, body);
            });
        }

        CodeFact.Header header(ExecutableElement ee) {
            var bounds = ee.getTypeParameters().stream()
                    .map(p -> p.getBounds().stream().map(this::typeText).collect(Collectors.joining("&")))
                    .collect(Collectors.joining(","));
            var thrown = ee.getThrownTypes().stream().map(this::typeText).collect(Collectors.joining(","));
            var lock = !ee.getModifiers().contains(Modifier.SYNCHRONIZED)
                    ? ""
                    : ee.getModifiers().contains(Modifier.STATIC) ? SymbolKeys.enclosingTypeFq(ee) : "this";
            return new CodeFact.Header(bounds, lock, thrown, ee.isVarArgs());
        }

        private void node(String kind, String label, String type, int local, Tree tree, Runnable children) {
            var at = nodes.size();
            var line = lineAt(positions.getStartPosition(cu, tree));
            var endLine = Math.max(line, lineAt(positions.getEndPosition(cu, tree)));
            nodes.add(new Node(kind, label, type, local, 1, line, endLine));
            children.run();
            nodes.set(at, new Node(kind, label, type, local, nodes.size() - at, line, endLine));
        }

        private int lineAt(long position) {
            return position < 0 ? 0 : (int) cu.getLineMap().getLineNumber(position);
        }

        @Override
        public Void scan(@Nullable Tree tree, Void p) {
            if (tree == null
                    || tree instanceof ModifiersTree
                    || tree instanceof EmptyStatementTree
                    || (tree instanceof StatementTree st && isGeneratedNullCheck(st, cu, bodyStart, bodyEnd))) {
                return null;
            }
            var outer = path;
            path = new TreePath(outer, tree);
            try {
                write(tree);
            } finally {
                path = outer;
            }
            return null;
        }

        private void write(Tree tree) {
            switch (tree) {
                case ParenthesizedTree pt -> AstTrees.scan(this, pt.getExpression());
                case LiteralTree lt -> plain(tree, String.valueOf(lt.getValue()));
                case VariableTree vt -> {
                    var element = trees.getElement(path);
                    var local = element != null && isLocalKind(element.getKind()) ? localId(element) : NO_LOCAL;
                    node(
                            "VARIABLE",
                            vt.getName() + modifiers(vt.getModifiers()),
                            typeText(trees.getTypeMirror(path)),
                            local,
                            tree,
                            () -> AstTrees.scan(this, vt.getInitializer()));
                }
                case IdentifierTree id -> writeName(tree, id.getName().toString(), null);
                case MemberSelectTree ms -> writeName(tree, ms.getIdentifier().toString(), ms.getExpression());
                case MethodInvocationTree mi -> writeCall(mi);
                case NewClassTree nc -> {
                    var element = trees.getElement(path);
                    node("NEW_CLASS", element == null ? "" : reference(element), typeHere(), NO_LOCAL, tree, () -> {
                        AstTrees.scan(this, nc.getEnclosingExpression());
                        // The constructor of an anonymous class takes what the one of its superclass does.
                        if (nc.getClassBody() != null) {
                            writeType(nc.getIdentifier());
                        }
                        AstTrees.scan(this, nc.getArguments());
                        AstTrees.scan(this, nc.getClassBody());
                    });
                }
                case MemberReferenceTree mr -> {
                    var element = trees.getElement(path);
                    var label = element == null ? mr.getName().toString() : reference(element);
                    plain(tree, mr.getMode() + " " + label);
                }
                case NewArrayTree na -> plain(tree, na.getInitializers() == null ? "" : "{}");
                case LabeledStatementTree ls -> {
                    jumpLabels.add(ls.getLabel().toString());
                    plain(tree, "");
                    jumpLabels.removeLast();
                }
                case BreakTree bt -> plain(tree, jumpTarget(bt.getLabel()));
                case ContinueTree ct -> plain(tree, jumpTarget(ct.getLabel()));
                case CaseTree ct -> plain(tree, ct.getCaseKind().name());
                case ClassTree ct -> {
                    if (trees.getElement(path) instanceof TypeElement type) {
                        classes.add(type);
                        plain(tree, ct.getSimpleName().toString());
                        classes.removeLast();
                    }
                }
                case MethodTree mt -> plain(tree, mt.getName() + modifiers(mt.getModifiers()));
                case LambdaExpressionTree lt ->
                    node("LAMBDA_EXPRESSION", "", typeHere(), NO_LOCAL, tree, () -> {
                        AstTrees.scan(this, lt.getParameters());
                        AstTrees.scan(this, lambdaResult(lt.getBody()));
                    });
                case IfTree it ->
                    plainWith(it, "", () -> {
                        AstTrees.scan(this, it.getCondition());
                        writeBranch(it.getThenStatement());
                        writeBranch(it.getElseStatement());
                    });
                case ForLoopTree fl ->
                    plainWith(
                            fl,
                            fl.getInitializer().size() + ";" + fl.getUpdate().size(),
                            () -> {
                                AstTrees.scan(this, fl.getInitializer());
                                AstTrees.scan(this, fl.getCondition());
                                AstTrees.scan(this, fl.getUpdate());
                                writeBranch(fl.getStatement());
                            });
                case EnhancedForLoopTree ef ->
                    plainWith(ef, "", () -> {
                        AstTrees.scan(this, ef.getVariable());
                        AstTrees.scan(this, ef.getExpression());
                        writeBranch(ef.getStatement());
                    });
                case WhileLoopTree wl ->
                    plainWith(wl, "", () -> {
                        AstTrees.scan(this, wl.getCondition());
                        writeBranch(wl.getStatement());
                    });
                case DoWhileLoopTree dw ->
                    plainWith(dw, "", () -> {
                        writeBranch(dw.getStatement());
                        AstTrees.scan(this, dw.getCondition());
                    });
                default -> {
                    if (isType(tree)) {
                        writeType(tree);
                    } else {
                        plain(tree, "");
                    }
                }
            }
        }

        @SuppressWarnings("DataFlowIssue")
        private void plain(Tree tree, String label) {
            node(tree.getKind().name(), label, typeHere(), NO_LOCAL, tree, () -> super.scan(tree, null));
        }

        private void plainWith(Tree tree, String label, Runnable children) {
            node(tree.getKind().name(), label, "", NO_LOCAL, tree, children);
        }

        /** A name, or what comes after the dot of {@code qualifier}. */
        private void writeName(Tree tree, String name, @Nullable ExpressionTree qualifier) {
            var element = trees.getElement(path);
            if (name.equals("this") || name.equals("super")) {
                var type =
                        qualifier != null && element != null && element.getEnclosingElement() instanceof TypeElement te
                                ? te
                                : classes.getLast();
                node("THIS", instanceOf(type::equals, name), "", NO_LOCAL, tree, () -> {});
            } else if (element != null && isLocalKind(element.getKind())) {
                node("IDENTIFIER", name, typeHere(), localId(element), tree, () -> {});
            } else if (element instanceof TypeElement || element instanceof TypeParameterElement) {
                writeType(tree);
            } else if (name.equals("class") && qualifier != null) {
                node(
                        "CLASS_LITERAL",
                        typeText(trees.getTypeMirror(new TreePath(path, qualifier))),
                        typeHere(),
                        NO_LOCAL,
                        tree,
                        () -> {});
            } else if (element instanceof VariableElement ve && ve.getConstantValue() != null) {
                // Copies of a class have copies of its constants.
                var type = typeText(ve.asType());
                node("IDENTIFIER", name + "=" + type + ":" + ve.getConstantValue(), type, NO_LOCAL, tree, () -> {});
            } else {
                var label = element == null ? name : reference(element);
                node("IDENTIFIER", label, typeHere(), NO_LOCAL, tree, () -> writeReceiver(element, tree, qualifier));
            }
        }

        private void writeCall(MethodInvocationTree call) {
            var element = trees.getElement(path);
            var select = AstTrees.unwrapParens(call.getMethodSelect());
            var label = element == null ? AstTrees.simpleCallName(call) : reference(element);
            node("METHOD_INVOCATION", label, typeHere(), NO_LOCAL, call, () -> {
                var outer = path;
                path = new TreePath(outer, select);
                writeReceiver(element, select, select instanceof MemberSelectTree ms ? ms.getExpression() : null);
                path = outer;
                for (var type : call.getTypeArguments()) {
                    AstTrees.scan(this, type);
                }
                AstTrees.scan(this, call.getArguments());
            });
        }

        /** What an instance member is taken from: an expression, or the {@code this} that the code may leave out. */
        private void writeReceiver(@Nullable Element member, Tree tree, @Nullable ExpressionTree qualifier) {
            var isStatic = member != null && member.getModifiers().contains(Modifier.STATIC);
            if (qualifier == null) {
                if (member != null && !isStatic && member.getEnclosingElement() instanceof TypeElement) {
                    node(
                            "THIS",
                            instanceOf(type -> symbols.hasMember(type, member), "this"),
                            "",
                            NO_LOCAL,
                            tree,
                            () -> {});
                }
            } else if (!isStatic || !(trees.getElement(new TreePath(path, qualifier)) instanceof TypeElement)) {
                AstTrees.scan(this, qualifier);
            }
        }

        /** {@code this} for the object of the method itself, and another label for those around it and inside of it. */
        private String instanceOf(Predicate<TypeElement> isMeant, String name) {
            for (var i = classes.size() - 1; i >= 0; i--) {
                if (isMeant.test(classes.get(i))) {
                    return i == ownClass ? name : name + " " + (i - ownClass);
                }
            }
            return name;
        }

        private static String modifiers(ModifiersTree modifiers) {
            var kept = new StringBuilder();
            for (var modifier : List.of(Modifier.STATIC, Modifier.SYNCHRONIZED, Modifier.VOLATILE)) {
                if (modifiers.getFlags().contains(modifier)) {
                    kept.append(' ').append(modifier);
                }
            }
            return kept.toString();
        }

        private void writeType(Tree tree) {
            var mirror = trees.getTypeMirror(tree == path.getLeaf() ? path : new TreePath(path, tree));
            node("TYPE", typeText(mirror), "", NO_LOCAL, tree, () -> {});
        }

        /** The statement of a branch or loop, as if it had braces. */
        private void writeBranch(@Nullable StatementTree statement) {
            if (statement == null || statement instanceof BlockTree) {
                AstTrees.scan(this, statement);
            } else {
                node("BLOCK", "", "", NO_LOCAL, statement, () -> AstTrees.scan(this, statement));
            }
        }

        private String jumpTarget(@Nullable CharSequence label) {
            return label == null ? "" : "outer " + (jumpLabels.size() - jumpLabels.lastIndexOf(label.toString()));
        }

        private String reference(Element element) {
            var owner = element instanceof TypeElement ? element : element.getEnclosingElement();
            if (owner instanceof TypeElement te) {
                referencedTypes.add(te);
            }
            return encodeElement(element);
        }

        private int localId(Element element) {
            var known = locals.get(element);
            if (known != null) {
                return known;
            }
            locals.put(element, locals.size());
            return locals.size() - 1;
        }

        private String typeHere() {
            return typeText(trees.getTypeMirror(path));
        }

        private String typeText(@Nullable TypeMirror mirror) {
            if (mirror == null) {
                return "";
            }
            out = new StringBuilder();
            appendCanonicalType(mirror, 0);
            return out.toString();
        }

        private void appendCanonicalType(TypeMirror mirror, int depth) {
            if (depth >= MAX_TYPE_DEPTH) {
                out.append(symbols.erasedTypeName(mirror));
                return;
            }
            switch (mirror) {
                case PrimitiveType pt -> out.append(pt.getKind().name().toLowerCase(Locale.ROOT));
                case NoType nt when nt.getKind() == TypeKind.VOID -> out.append("void");
                case NoType nt when nt.getKind() == TypeKind.NONE -> out.append("none");
                case NullType ignored -> out.append("null");
                case ArrayType at -> {
                    appendCanonicalType(at.getComponentType(), depth + 1);
                    out.append("[]");
                }
                case DeclaredType dt -> appendDeclaredType(dt, depth);
                case TypeVariable tv -> appendTypeVariable(tv, depth);
                case WildcardType wt -> appendWildcard(wt, depth);
                case IntersectionType it -> appendJoined(it.getBounds(), '&', depth + 1);
                case UnionType ut -> appendJoined(ut.getAlternatives(), '|', depth + 1);
                default -> out.append(symbols.erasedTypeName(mirror));
            }
        }

        private void appendJoined(List<? extends TypeMirror> types, char separator, int depth) {
            for (var i = 0; i < types.size(); i++) {
                if (i > 0) {
                    out.append(separator);
                }
                appendCanonicalType(types.get(i), depth);
            }
        }

        private void appendDeclaredType(DeclaredType dt, int depth) {
            if (dt.asElement() instanceof TypeElement te) {
                referencedTypes.add(te);
            }
            if (dt.getEnclosingType() instanceof DeclaredType enc
                    && !enc.getTypeArguments().isEmpty()) {
                appendCanonicalType(enc, depth + 1);
                out.append('.').append(dt.asElement().getSimpleName());
            } else if (dt.asElement() instanceof TypeElement te) {
                out.append(te.getQualifiedName().isEmpty() ? te.getSimpleName() : te.getQualifiedName());
            } else {
                out.append(symbols.erasedTypeName(dt));
            }
            var args = dt.getTypeArguments();
            if (!args.isEmpty()) {
                out.append('<');
                appendJoined(args, ',', depth + 1);
                out.append('>');
            }
        }

        private void appendTypeVariable(TypeVariable tv, int depth) {
            var el = tv.asElement();
            var normalized = el != null ? typeVars.get(el) : null;
            if (normalized != null) {
                out.append(normalized);
                return;
            }
            if (el instanceof TypeParameterElement tpe && !isCapturedWildcard(tpe)) {
                var enclosing = tpe.getEnclosingElement();
                if (enclosing instanceof TypeElement te) {
                    referencedTypes.add(te);
                    out.append(te.getQualifiedName()).append('#').append(tpe.getSimpleName());
                } else {
                    out.append("TV:").append(tpe.getSimpleName());
                }
                return;
            }
            // Captured wildcards carry arbitrary per-file numbers (`capture#1`, `capture#2`);
            // normalize them by their bounds so alpha-equivalent wildcard methods match.
            out.append("CAPTURE[");
            appendCanonicalType(tv.getUpperBound(), depth + 1);
            out.append('|');
            appendCanonicalType(tv.getLowerBound(), depth + 1);
            out.append(']');
        }

        private void appendWildcard(WildcardType wt, int depth) {
            if (wt.getExtendsBound() != null) {
                out.append("? extends ");
                appendCanonicalType(wt.getExtendsBound(), depth + 1);
            } else if (wt.getSuperBound() != null) {
                out.append("? super ");
                appendCanonicalType(wt.getSuperBound(), depth + 1);
            } else {
                out.append('?');
            }
        }
    }

    private static boolean isCapturedWildcard(TypeParameterElement tpe) {
        return tpe.getEnclosingElement() == null
                || tpe.getSimpleName().toString().startsWith("capture#");
    }

    private static boolean isType(Tree tree) {
        return switch (tree.getKind()) {
            case PRIMITIVE_TYPE,
                    ARRAY_TYPE,
                    PARAMETERIZED_TYPE,
                    ANNOTATED_TYPE,
                    UNION_TYPE,
                    INTERSECTION_TYPE,
                    EXTENDS_WILDCARD,
                    SUPER_WILDCARD,
                    UNBOUNDED_WILDCARD -> true;
            default -> false;
        };
    }

    /** The expression that a lambda gives, for {@code x -> f(x)} and {@code x -> { return f(x); }} alike. */
    private static Tree lambdaResult(Tree body) {
        return body instanceof BlockTree block
                        && block.getStatements().size() == 1
                        && block.getStatements().getFirst() instanceof ReturnTree only
                        && only.getExpression() != null
                ? only.getExpression()
                : body;
    }

    private boolean isGeneratedNullCheck(StatementTree stmt, CompilationUnitTree cu, long bodyStart, long bodyEnd) {
        if (bodyStart < 0) {
            return false;
        }
        var start = positions.getStartPosition(cu, stmt);
        // Any user statement written inside `{ ... }` starts strictly after `{` (`bodyStart`)
        // and before `}` (`bodyEnd`). Processor-generated checks (e.g. Lombok `@NonNull`) either
        // have NOPOS (< 0) or carry the position of the `@NonNull` parameter/annotation before `{`.
        var outsideBody = start < 0 || start <= bodyStart || (bodyEnd > bodyStart && start >= bodyEnd);
        if (!outsideBody) {
            return false;
        }
        return switch (stmt) {
            case IfTree it ->
                it.getElseStatement() == null
                        && isNullEqualityCheck(it.getCondition())
                        && AstTrees.isSingleThrow(it.getThenStatement());
            case ExpressionStatementTree est -> est.getExpression() instanceof MethodInvocationTree;
            case AssertTree ignored -> true;
            default -> false;
        };
    }

    private static boolean isNullEqualityCheck(ExpressionTree expr) {
        return AstTrees.unwrapParens(expr) instanceof BinaryTree bt
                && bt.getKind() == Tree.Kind.EQUAL_TO
                && (bt.getLeftOperand().getKind() == Tree.Kind.NULL_LITERAL
                        || bt.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL);
    }

    private String encodeElement(Element el) {
        return switch (el) {
            case ExecutableElement ee -> {
                var k = symbols.symbolKey(ee);
                yield k != null ? k : ee.getSimpleName().toString();
            }
            case VariableElement ve -> {
                var k = symbols.symbolKey(ve);
                yield k != null ? k : ve.getSimpleName().toString();
            }
            case TypeElement te -> te.getQualifiedName().toString();
            default -> el.getKind().name() + ":" + el.getSimpleName();
        };
    }

    private static boolean isLocalKind(ElementKind kind) {
        return kind == ElementKind.LOCAL_VARIABLE
                || kind == ElementKind.PARAMETER
                || kind == ElementKind.EXCEPTION_PARAMETER
                || kind == ElementKind.RESOURCE_VARIABLE
                || kind == ElementKind.BINDING_VARIABLE;
    }
}
