package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssertTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BindingPatternTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.PrimitiveTypeTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.CloneFact;
import io.pfaulabs.jakiri.semantic.hash.Sha256Writer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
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
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Produces an alpha-normalized, symbol-resolved structural fingerprint of a method body for
 * {@code semantic-clone}. Local variables, parameters, and method type parameters are normalized
 * by first-seen order ({@code $0}, {@code $1}, ... and {@code T0}, {@code T1}, ...), while all
 * non-local calls, fields, and parameterized types are encoded by their resolved semantic keys.
 */
final class CloneFingerprinter {
    private static final int MIN_AST_NODES = 20;
    private static final int MIN_STATEMENTS = 3;
    private static final int MAX_TYPE_DEPTH = 12;
    private static final Set<String> BOILERPLATE_METHODS = Set.of("equals", "hashCode", "toString", "compareTo");
    private static final HexFormat HEX = HexFormat.of();
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(Sha256Writer::newSha256);

    private final Trees trees;
    private final SourcePositions positions;
    private final SymbolKeys symbols;
    private final Function<TypeElement, @Nullable String> externalOriginResolver;

    CloneFingerprinter(
            Trees trees, SymbolKeys symbols, Function<TypeElement, @Nullable String> externalOriginResolver) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = symbols;
        this.externalOriginResolver = externalOriginResolver;
    }

    @Nullable CloneFact fingerprint(MethodTree node, TreePath methodPath, ExecutableElement ee) {
        var body = node.getBody();
        if (body == null) {
            return null;
        }
        var stmts = body.getStatements();
        if (stmts.isEmpty() || BOILERPLATE_METHODS.contains(ee.getSimpleName().toString())) {
            return null;
        }
        var cu = methodPath.getCompilationUnit();
        var bodyStart = cu != null ? positions.getStartPosition(cu, body) : -1L;
        var bodyEnd = cu != null ? positions.getEndPosition(cu, body) : -1L;
        if (!hasAtLeastUserStatements(stmts, MIN_STATEMENTS, cu, bodyStart, bodyEnd)) {
            return null;
        }

        var tokenizer = new BodyTokenizer(new TreePath(methodPath, body), cu, bodyStart, bodyEnd);
        tokenizer.appendHeader(ee);
        AstTrees.scan(tokenizer, stmts);

        if (tokenizer.nodeCount < MIN_AST_NODES || tokenizer.statementCount < MIN_STATEMENTS) {
            return null;
        }
        return new CloneFact(
                sha256Hex(tokenizer.tokens.toString()),
                tokenizer.nodeCount,
                tokenizer.statementCount,
                resolveExternalOrigins(tokenizer.referencedTypes));
    }

    private Map<String, String> resolveExternalOrigins(Set<TypeElement> referencedTypes) {
        if (referencedTypes.isEmpty()) {
            return Map.of();
        }
        Map<String, String> origins = null;
        for (var te : referencedTypes) {
            var origin = externalOriginResolver.apply(te);
            if (origin != null) {
                var fq = te.getQualifiedName().toString();
                if (!fq.isEmpty()) {
                    if (origins == null) {
                        origins = new TreeMap<>();
                    }
                    origins.put(fq, origin);
                }
            }
        }
        return origins == null ? Map.of() : origins;
    }

    private final class BodyTokenizer extends TreeScanner<Void, Void> {
        private final Map<Element, Integer> locals = new HashMap<>();
        private final Map<Element, String> typeVars = new HashMap<>();
        private final Set<TypeElement> referencedTypes = new HashSet<>();
        private final StringBuilder tokens = new StringBuilder(256);
        private final @Nullable CompilationUnitTree cu;
        private final long bodyStart;
        private final long bodyEnd;
        private TreePath currentPath;
        private int nodeCount;
        private int statementCount;

        BodyTokenizer(TreePath bodyPath, @Nullable CompilationUnitTree cu, long bodyStart, long bodyEnd) {
            this.currentPath = bodyPath;
            this.cu = cu;
            this.bodyStart = bodyStart;
            this.bodyEnd = bodyEnd;
        }

        void appendHeader(ExecutableElement ee) {
            var typeParams = ee.getTypeParameters();
            for (var i = 0; i < typeParams.size(); i++) {
                typeVars.put(typeParams.get(i), "T" + i);
            }
            if (!typeParams.isEmpty()) {
                tokens.append("TPARAMS(").append(typeParams.size()).append("):");
                for (var i = 0; i < typeParams.size(); i++) {
                    tokens.append('T').append(i).append(':');
                    var bounds = typeParams.get(i).getBounds();
                    for (var j = 0; j < bounds.size(); j++) {
                        if (j > 0) {
                            tokens.append('&');
                        }
                        appendCanonicalType(bounds.get(j), 0);
                    }
                    tokens.append(',');
                }
                tokens.append('\n');
            }
            // Encode return type and parameter signature (preserving generic type arguments, alpha-renaming locals)
            tokens.append("RET:");
            appendCanonicalType(ee.getReturnType(), 0);
            tokens.append('\n');
            tokens.append("PARAMS(").append(ee.getParameters().size()).append("):");
            for (var param : ee.getParameters()) {
                var id = registerLocal(locals, param);
                appendCanonicalType(param.asType(), 0);
                tokens.append("=$").append(id).append(',');
            }
            tokens.append('\n');
            for (var thrown : ee.getThrownTypes()) {
                if (thrown instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                    referencedTypes.add(te);
                }
            }
        }

        @Override
        public Void scan(@Nullable Tree tree, Void p) {
            if (tree == null) {
                return null;
            }
            if (tree instanceof StatementTree st && isGeneratedNullCheck(st, cu, bodyStart, bodyEnd)) {
                return null;
            }
            nodeCount++;
            if (isCountedUserStatement(tree)) {
                statementCount++;
            }
            tokens.append('(').append(tree.getKind().name());
            if (tree instanceof LiteralTree lt) {
                var v = lt.getValue();
                tokens.append('=')
                        .append(v == null ? "null" : v.getClass().getSimpleName() + ":" + v)
                        .append(')');
                return null;
            }
            if (tree instanceof PrimitiveTypeTree pt) {
                tokens.append('=').append(pt.getPrimitiveTypeKind().name()).append(')');
                return null;
            }
            var prev = currentPath;
            var nodePath = new TreePath(prev, tree);
            currentPath = nodePath;
            try {
                appendNodeSpecifics(tree, nodePath);
                super.scan(tree, p);
                tokens.append(')');
                return null;
            } finally {
                currentPath = prev;
            }
        }

        private void appendNodeSpecifics(Tree tree, TreePath path) {
            switch (tree) {
                case VariableTree vt -> {
                    appendResolvedRef(path, null, null);
                    appendTypeMirror(path, ":T=");
                }
                case IdentifierTree id -> appendIdentifier(id, path);
                case MemberSelectTree ms -> appendResolvedRef(path, "=SEL:", ms.getIdentifier());
                case MethodInvocationTree mi -> {
                    appendResolvedElement(path, "=CALL:");
                    appendTypeMirror(path, ":RT=");
                }
                case NewClassTree nc -> {
                    appendResolvedElement(path, "=NEW:");
                    appendTypeMirror(path, ":NT=");
                }
                case MemberReferenceTree mr -> appendMemberReference(mr, path);
                case TypeCastTree tc -> appendTypeMirror(path, "=CAST:");
                case InstanceOfTree io -> {
                    if (io.getType() != null) {
                        appendTypeMirror(new TreePath(path, io.getType()), "=IOF:");
                    }
                }
                case BindingPatternTree bp -> {
                    var varPath = new TreePath(path, bp.getVariable());
                    var ve = trees.getElement(varPath);
                    if (ve != null) {
                        tokens.append("=BIND:$").append(registerLocal(locals, ve));
                    }
                    appendTypeMirror(varPath, ":BT=");
                }
                default -> {}
            }
        }

        private void appendResolvedRef(
                TreePath path, @Nullable String fallbackPrefix, @Nullable CharSequence fallbackName) {
            var el = trees.getElement(path);
            if (el != null) {
                tokens.append('=').append(encodeRef(el));
            } else if (fallbackPrefix != null) {
                tokens.append(fallbackPrefix).append(fallbackName);
            }
        }

        private void appendIdentifier(IdentifierTree id, TreePath path) {
            var raw = id.getName().toString();
            if (raw.equals("this") || raw.equals("super")) {
                tokens.append('=').append(raw);
                return;
            }
            appendResolvedRef(path, "=RAW:", raw);
        }

        private void appendResolvedElement(TreePath path, String prefix) {
            var el = trees.getElement(path);
            if (el != null) {
                recordElementOwnerType(el);
                tokens.append(prefix).append(encodeElement(el));
            }
        }

        private void appendMemberReference(MemberReferenceTree mr, TreePath path) {
            var el = trees.getElement(path);
            tokens.append("=MREF:").append(mr.getMode().name());
            if (el != null) {
                recordElementOwnerType(el);
                tokens.append(':').append(encodeElement(el));
            }
        }

        private void appendTypeMirror(TreePath path, String prefix) {
            var tm = trees.getTypeMirror(path);
            if (tm != null) {
                tokens.append(prefix);
                appendCanonicalType(tm, 0);
            }
        }

        private void appendCanonicalType(TypeMirror mirror, int depth) {
            if (depth >= MAX_TYPE_DEPTH) {
                tokens.append(symbols.erasedTypeName(mirror));
                return;
            }
            switch (mirror) {
                case PrimitiveType pt -> tokens.append(pt.getKind().name().toLowerCase(Locale.ROOT));
                case NoType nt when nt.getKind() == TypeKind.VOID -> tokens.append("void");
                case NoType nt when nt.getKind() == TypeKind.NONE -> tokens.append("none");
                case NullType ignored -> tokens.append("null");
                case ArrayType at -> {
                    appendCanonicalType(at.getComponentType(), depth + 1);
                    tokens.append("[]");
                }
                case DeclaredType dt -> appendDeclaredType(dt, depth);
                case TypeVariable tv -> appendTypeVariable(tv, depth);
                case WildcardType wt -> appendWildcard(wt, depth);
                case IntersectionType it -> {
                    var bounds = it.getBounds();
                    for (var i = 0; i < bounds.size(); i++) {
                        if (i > 0) {
                            tokens.append('&');
                        }
                        appendCanonicalType(bounds.get(i), depth + 1);
                    }
                }
                case UnionType ut -> {
                    var alts = ut.getAlternatives();
                    for (var i = 0; i < alts.size(); i++) {
                        if (i > 0) {
                            tokens.append('|');
                        }
                        appendCanonicalType(alts.get(i), depth + 1);
                    }
                }
                default -> tokens.append(symbols.erasedTypeName(mirror));
            }
        }

        private void appendDeclaredType(DeclaredType dt, int depth) {
            if (dt.asElement() instanceof TypeElement te) {
                referencedTypes.add(te);
            }
            if (dt.getEnclosingType() instanceof DeclaredType enc
                    && !enc.getTypeArguments().isEmpty()) {
                appendCanonicalType(enc, depth + 1);
                tokens.append('.').append(dt.asElement().getSimpleName());
            } else if (dt.asElement() instanceof TypeElement te) {
                tokens.append(te.getQualifiedName());
            } else {
                tokens.append(symbols.erasedTypeName(dt));
            }
            var args = dt.getTypeArguments();
            if (!args.isEmpty()) {
                tokens.append('<');
                for (var i = 0; i < args.size(); i++) {
                    if (i > 0) {
                        tokens.append(',');
                    }
                    appendCanonicalType(args.get(i), depth + 1);
                }
                tokens.append('>');
            }
        }

        private void appendTypeVariable(TypeVariable tv, int depth) {
            var el = tv.asElement();
            var normalized = el != null ? typeVars.get(el) : null;
            if (normalized != null) {
                tokens.append(normalized);
                return;
            }
            if (el instanceof TypeParameterElement tpe && !isCapturedWildcard(tpe)) {
                var enclosing = tpe.getEnclosingElement();
                if (enclosing instanceof TypeElement te) {
                    referencedTypes.add(te);
                    tokens.append(te.getQualifiedName()).append('#').append(tpe.getSimpleName());
                } else {
                    tokens.append("TV:").append(tpe.getSimpleName());
                }
                return;
            }
            // Captured wildcards carry arbitrary per-file numbers (`capture#1`, `capture#2`);
            // normalize them by their bounds so alpha-equivalent wildcard methods match.
            tokens.append("CAPTURE[");
            appendCanonicalType(tv.getUpperBound(), depth + 1);
            tokens.append('|');
            appendCanonicalType(tv.getLowerBound(), depth + 1);
            tokens.append(']');
        }

        private void appendWildcard(WildcardType wt, int depth) {
            if (wt.getExtendsBound() != null) {
                tokens.append("? extends ");
                appendCanonicalType(wt.getExtendsBound(), depth + 1);
            } else if (wt.getSuperBound() != null) {
                tokens.append("? super ");
                appendCanonicalType(wt.getSuperBound(), depth + 1);
            } else {
                tokens.append('?');
            }
        }

        private String encodeRef(Element el) {
            if (isLocalKind(el.getKind())) {
                return "$" + registerLocal(locals, el);
            }
            var normalizedTv = typeVars.get(el);
            if (normalizedTv != null) {
                return "TP:" + normalizedTv;
            }
            recordElementOwnerType(el);
            return encodeElement(el);
        }

        private void recordElementOwnerType(Element el) {
            if (el instanceof TypeElement te) {
                referencedTypes.add(te);
            } else if (el.getEnclosingElement() instanceof TypeElement te) {
                referencedTypes.add(te);
            }
        }
    }

    private static boolean isCapturedWildcard(TypeParameterElement tpe) {
        return tpe.getEnclosingElement() == null
                || tpe.getSimpleName().toString().startsWith("capture#");
    }

    private static boolean isCountedUserStatement(Tree tree) {
        return tree instanceof StatementTree && !(tree instanceof BlockTree);
    }

    private boolean isGeneratedNullCheck(
            StatementTree stmt, @Nullable CompilationUnitTree cu, long bodyStart, long bodyEnd) {
        if (cu == null || bodyStart < 0) {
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

    private boolean hasAtLeastUserStatements(
            List<? extends StatementTree> stmts,
            int minStatements,
            @Nullable CompilationUnitTree cu,
            long bodyStart,
            long bodyEnd) {
        var counter = new StatementCounter(minStatements, cu, bodyStart, bodyEnd);
        AstTrees.scan(counter, stmts);
        return counter.count >= minStatements;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private final class StatementCounter extends TreeScanner<Void, Void> {
        private final int limit;
        private final @Nullable CompilationUnitTree cu;
        private final long bodyStart;
        private final long bodyEnd;
        private int count;

        @Override
        public Void scan(@Nullable Tree tree, Void p) {
            if (tree == null || count >= limit) {
                return null;
            }
            if (tree instanceof StatementTree st && isGeneratedNullCheck(st, cu, bodyStart, bodyEnd)) {
                return null;
            }
            if (isCountedUserStatement(tree)) {
                count++;
                if (count >= limit) {
                    return null;
                }
            }
            return super.scan(tree, p);
        }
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

    private static int registerLocal(Map<Element, Integer> locals, Element el) {
        var existing = locals.get(el);
        if (existing != null) {
            return existing;
        }
        var id = locals.size();
        locals.put(el, id);
        return id;
    }

    private static String sha256Hex(String input) {
        var sha256 = SHA256.get();
        sha256.reset();
        var digest = sha256.digest(input.getBytes(StandardCharsets.UTF_8));
        return HEX.formatHex(digest, 0, 16);
    }
}
