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
        if (stmts.isEmpty()) {
            return null;
        }
        if (BOILERPLATE_METHODS.contains(ee.getSimpleName().toString())) {
            return null;
        }
        if (stmts.size() < MIN_STATEMENTS && !hasAtLeastStatements(stmts, MIN_STATEMENTS)) {
            return null;
        }

        Map<Element, Integer> locals = new HashMap<>();
        var tokens = new StringBuilder(256);

        // Encode return type and parameter signature (types only, names alpha-renamed)
        tokens.append("RET:").append(symbols.erasedTypeName(ee.getReturnType())).append('\n');
        tokens.append("PARAMS(").append(ee.getParameters().size()).append("):");
        for (var param : ee.getParameters()) {
            var id = registerLocal(locals, param);
            tokens.append(symbols.erasedTypeName(param.asType())).append("=$").append(id).append(',');
        }
        tokens.append('\n');

        var counts = new int[2]; // [0] = nodeCount, [1] = statementCount
        new TreeScanner<Void, Void>() {
            private TreePath currentPath = new TreePath(methodPath, body);

            @Override
            public Void scan(Tree tree, Void p) {
                if (tree == null) return null;
                counts[0]++;
                if (tree instanceof StatementTree && !(tree instanceof BlockTree)) {
                    counts[1]++;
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
                    case VariableTree vt -> {
                        var el = trees.getElement(path);
                        if (el != null) {
                            tokens.append('=').append(encodeRef(el, locals));
                        }
                    }
                    case IdentifierTree id -> {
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
                    case MemberSelectTree ms -> {
                        var el = trees.getElement(path);
                        if (el != null) {
                            tokens.append('=').append(encodeRef(el, locals));
                        } else {
                            tokens.append("=SEL:").append(ms.getIdentifier());
                        }
                    }
                    case MethodInvocationTree mi -> {
                        var el = trees.getElement(path);
                        if (el != null) {
                            tokens.append("=CALL:").append(encodeElement(el));
                        }
                    }
                    case NewClassTree nc -> {
                        var el = trees.getElement(path);
                        if (el != null) {
                            tokens.append("=NEW:").append(encodeElement(el));
                        }
                    }
                    case MemberReferenceTree mr -> {
                        var el = trees.getElement(path);
                        tokens.append("=MREF:").append(mr.getMode().name());
                        if (el != null) {
                            tokens.append(':').append(encodeElement(el));
                        }
                    }
                    case TypeCastTree tc -> {
                        var tm = trees.getTypeMirror(path);
                        if (tm != null) {
                            tokens.append("=CAST:").append(symbols.erasedTypeName(tm));
                        }
                    }
                    case InstanceOfTree io -> {
                        if (io.getType() != null) {
                            var tm = trees.getTypeMirror(new TreePath(path, io.getType()));
                            if (tm != null) {
                                tokens.append("=IOF:").append(symbols.erasedTypeName(tm));
                            }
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
        }.scan(stmts, null);

        if (counts[0] < MIN_AST_NODES || counts[1] < MIN_STATEMENTS) {
            return null;
        }
        return new CloneFact(sha256Hex(tokens.toString()), counts[0], counts[1]);
    }

    private static boolean hasAtLeastStatements(List<? extends StatementTree> stmts, int minStatements) {
        var count = new int[]{0};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (tree == null || count[0] >= minStatements) return null;
                if (tree instanceof StatementTree && !(tree instanceof BlockTree)) {
                    count[0]++;
                    if (count[0] >= minStatements) return null;
                }
                return super.scan(tree, p);
            }
        }.scan(stmts, null);
        return count[0] >= minStatements;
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
