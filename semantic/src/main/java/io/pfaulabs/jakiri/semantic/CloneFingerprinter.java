package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.CloneFact;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap; // determinism: lookup only
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Produces an alpha-normalized, symbol-resolved structural fingerprint of a method body for
 * {@code semantic-clone}. Local variables and parameters are normalized by first-seen order
 * ({@code $0}, {@code $1}, ...), while all non-local calls, fields, and types are encoded by
 * their resolved semantic keys.
 */
@RequiredArgsConstructor
final class CloneFingerprinter {
    private static final int MIN_AST_NODES = 20;
    private static final int MIN_STATEMENTS = 3;
    private static final Set<String> BOILERPLATE_METHODS = Set.of(
            "equals", "hashCode", "toString", "compareTo"
    );
    private static final HexFormat HEX = HexFormat.of();

    private final Trees trees;
    private final SymbolKeys symbols;
    private final MessageDigest sha256 = createSha256();

    CloneFact fingerprint(MethodTree node, TreePath methodPath, ExecutableElement ee) {
        var body = node.getBody();
        if (body == null) {
            return null;
        }
        var stmts = body.getStatements();
        if (stmts.isEmpty() || BOILERPLATE_METHODS.contains(ee.getSimpleName().toString())) {
            return null;
        }
        if (stmts.size() < MIN_STATEMENTS && !hasAtLeastStatements(stmts, MIN_STATEMENTS)) {
            return null;
        }

        var tokenizer = new BodyTokenizer(new TreePath(methodPath, body));
        tokenizer.appendHeader(ee);
        tokenizer.scan(stmts, null);

        if (tokenizer.nodeCount < MIN_AST_NODES || tokenizer.statementCount < MIN_STATEMENTS) {
            return null;
        }
        return new CloneFact(sha256Hex(tokenizer.tokens.toString()), tokenizer.nodeCount, tokenizer.statementCount);
    }

    private final class BodyTokenizer extends TreeScanner<Void, Void> {
        private final Map<Element, Integer> locals = new HashMap<>();
        private final StringBuilder tokens = new StringBuilder(256);
        private TreePath currentPath;
        private int nodeCount;
        private int statementCount;

        BodyTokenizer(TreePath bodyPath) {
            this.currentPath = bodyPath;
        }

        void appendHeader(ExecutableElement ee) {
            // Encode return type and parameter signature (types only, names alpha-renamed)
            tokens.append("RET:").append(symbols.erasedTypeName(ee.getReturnType())).append('\n');
            tokens.append("PARAMS(").append(ee.getParameters().size()).append("):");
            for (var param : ee.getParameters()) {
                var id = registerLocal(locals, param);
                tokens.append(symbols.erasedTypeName(param.asType())).append("=$").append(id).append(',');
            }
            tokens.append('\n');
        }

        @Override
        public Void scan(Tree tree, Void p) {
            if (tree == null) {
                return null;
            }
            nodeCount++;
            if (tree instanceof StatementTree && !(tree instanceof BlockTree)) {
                statementCount++;
            }
            tokens.append('(').append(tree.getKind().name());
            if (tree instanceof LiteralTree lt) {
                var v = lt.getValue();
                tokens.append('=').append(v == null ? "null" : v.getClass().getSimpleName() + ":" + v).append(')');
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
                var r = super.scan(tree, p);
                tokens.append(')');
                return r;
            } finally {
                currentPath = prev;
            }
        }

        private void appendNodeSpecifics(Tree tree, TreePath path) {
            switch (tree) {
                case VariableTree vt -> appendResolvedRef(path);
                case IdentifierTree id -> appendIdentifier(id, path);
                case MemberSelectTree ms -> appendMemberSelect(ms, path);
                case MethodInvocationTree mi -> appendResolvedElement(path, "=CALL:");
                case NewClassTree nc -> appendResolvedElement(path, "=NEW:");
                case MemberReferenceTree mr -> appendMemberReference(mr, path);
                case TypeCastTree tc -> appendTypeMirror(path, "=CAST:");
                case InstanceOfTree io -> {
                    if (io.getType() != null) {
                        appendTypeMirror(new TreePath(path, io.getType()), "=IOF:");
                    }
                }
                case BindingPatternTree bp -> {
                    var ve = trees.getElement(new TreePath(path, bp.getVariable()));
                    if (ve != null) {
                        tokens.append("=BIND:$").append(registerLocal(locals, ve));
                    }
                }
                default -> {}
            }
        }

        private void appendResolvedRef(TreePath path) {
            var el = trees.getElement(path);
            if (el != null) {
                tokens.append('=').append(encodeRef(el, locals));
            }
        }

        private void appendIdentifier(IdentifierTree id, TreePath path) {
            var raw = id.getName().toString();
            if ("this".equals(raw) || "super".equals(raw)) {
                tokens.append('=').append(raw);
                return;
            }
            var el = trees.getElement(path);
            if (el != null) {
                tokens.append('=').append(encodeRef(el, locals));
            } else {
                tokens.append("=RAW:").append(raw);
            }
        }

        private void appendMemberSelect(MemberSelectTree ms, TreePath path) {
            var el = trees.getElement(path);
            if (el != null) {
                tokens.append('=').append(encodeRef(el, locals));
            } else {
                tokens.append("=SEL:").append(ms.getIdentifier());
            }
        }

        private void appendResolvedElement(TreePath path, String prefix) {
            var el = trees.getElement(path);
            if (el != null) {
                tokens.append(prefix).append(encodeElement(el));
            }
        }

        private void appendMemberReference(MemberReferenceTree mr, TreePath path) {
            var el = trees.getElement(path);
            tokens.append("=MREF:").append(mr.getMode().name());
            if (el != null) {
                tokens.append(':').append(encodeElement(el));
            }
        }

        private void appendTypeMirror(TreePath path, String prefix) {
            var tm = trees.getTypeMirror(path);
            if (tm != null) {
                tokens.append(prefix).append(symbols.erasedTypeName(tm));
            }
        }
    }

    private static boolean hasAtLeastStatements(List<? extends StatementTree> stmts, int minStatements) {
        var counter = new StatementCounter(minStatements);
        counter.scan(stmts, null);
        return counter.count >= minStatements;
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class StatementCounter extends TreeScanner<Void, Void> {
        private final int limit;
        private int count;

        @Override
        public Void scan(Tree tree, Void p) {
            if (tree == null || count >= limit) {
                return null;
            }
            if (tree instanceof StatementTree && !(tree instanceof BlockTree)) {
                count++;
                if (count >= limit) {
                    return null;
                }
            }
            return super.scan(tree, p);
        }
    }

    private String encodeRef(Element el, Map<Element, Integer> locals) {
        if (isLocalKind(el.getKind())) {
            return "$" + registerLocal(locals, el);
        }
        return encodeElement(el);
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

    private String sha256Hex(String input) {
        sha256.reset();
        var digest = sha256.digest(input.getBytes(StandardCharsets.UTF_8));
        return HEX.formatHex(digest, 0, 16);
    }

    private static MessageDigest createSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
