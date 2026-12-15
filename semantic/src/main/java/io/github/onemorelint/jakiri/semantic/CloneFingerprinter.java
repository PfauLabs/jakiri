package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.github.onemorelint.jakiri.semantic.Facts.CloneFact;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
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
    private final Trees trees;
    private final SymbolKeys symbols;

    CloneFact fingerprint(MethodTree node, TreePath methodPath, ExecutableElement ee) {
        var body = node.getBody();
        if (body == null) {
            return null;
        }
        var locals = new ArrayList<Element>();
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
        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (tree == null) return null;
                counts[0]++;
                if (tree instanceof StatementTree && !(tree instanceof BlockTree)) {
                    counts[1]++;
                }
                tokens.append('(').append(tree.getKind().name());
                appendNodeSpecifics(tree, new TreePath(getCurrentPath(), tree));
                var r = super.scan(tree, p);
                tokens.append(')');
                return r;
            }

            private void appendNodeSpecifics(Tree tree, TreePath path) {
                switch (tree) {
                    case LiteralTree lt -> {
                        var v = lt.getValue();
                        tokens.append('=').append(v == null ? "null" : v.getClass().getSimpleName() + ":" + v);
                    }
                    case VariableTree vt -> {
                        var el = trees.getElement(path);
                        if (el != null && isLocalKind(el.getKind())) {
                            tokens.append("=$").append(registerLocal(locals, el));
                        } else if (el != null) {
                            tokens.append('=').append(encodeElement(el));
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
                    case PrimitiveTypeTree pt -> tokens.append('=').append(pt.getPrimitiveTypeKind().name());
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
        }.scan(new TreePath(methodPath, body), null);

        return new CloneFact(sha256Hex(tokens.toString()), counts[0], counts[1]);
    }

    private String encodeRef(Element el, List<Element> locals) {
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

    private static int registerLocal(List<Element> locals, Element el) {
        for (var i = 0; i < locals.size(); i++) {
            if (locals.get(i).equals(el)) {
                return i;
            }
        }
        locals.add(el);
        return locals.size() - 1;
    }

    private static String sha256Hex(String input) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            var digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            var sb = new StringBuilder(32);
            for (var i = 0; i < 16; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
