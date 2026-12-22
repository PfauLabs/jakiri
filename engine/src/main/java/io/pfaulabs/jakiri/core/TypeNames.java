package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.function.Consumer;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Extracts fully qualified type names referenced inside erased and generic {@link TypeFact}
 * signatures (skipping embedded {@code TYPE_USE} annotations and wildcard keywords).
 */
@UtilityClass
public final class TypeNames {

    public static void collectTypeNames(@Nullable TypeFact type, Consumer<String> out) {
        if (type == null) {
            return;
        }
        var base = stripArraySuffix(type.fqName());
        if (!base.isEmpty()) {
            out.accept(base);
        }
        var raw = type.rawText();
        if (raw.isEmpty() || raw.equals(type.fqName())) {
            return;
        }
        extractReferencedTypeNames(raw, out);
    }

    public static String stripArraySuffix(String fqName) {
        var end = fqName.length();
        while (end >= 2 && fqName.charAt(end - 2) == '[' && fqName.charAt(end - 1) == ']') {
            end -= 2;
        }
        return end == fqName.length() ? fqName : fqName.substring(0, end);
    }

    private static void extractReferencedTypeNames(String raw, Consumer<String> out) {
        var len = raw.length();
        var i = 0;
        while (i < len) {
            var c = raw.charAt(i);
            if (c == '@') {
                i = skipTypeUseAnnotation(raw, i, len);
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                var name = new StringBuilder();
                i = readName(raw, i, len, name);
                // javac writes an annotated type as `demo.@Valid Order`
                while (name.charAt(name.length() - 1) == '.' && i < len && raw.charAt(i) == '@') {
                    i = skipTypeUseAnnotation(raw, i, len);
                    while (i < len && raw.charAt(i) == ' ') {
                        i++;
                    }
                    i = readName(raw, i, len, name);
                }
                var token = name.toString();
                if (!token.equals("extends") && !token.equals("super")) {
                    out.accept(token);
                }
            } else {
                i++;
            }
        }
    }

    private static int readName(String raw, int start, int len, StringBuilder out) {
        var i = start;
        while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.')) {
            out.append(raw.charAt(i++));
        }
        return i;
    }

    private static int skipTypeUseAnnotation(String raw, int i, int len) {
        do {
            i++;
        } while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.'));
        if (i < len && raw.charAt(i) == '(') {
            var depth = 1;
            i++;
            while (i < len && depth > 0) {
                var ch = raw.charAt(i++);
                if (ch == '"') {
                    while (i < len) {
                        var sc = raw.charAt(i++);
                        if (sc == '\\' && i < len) {
                            i++;
                        } else if (sc == '"') {
                            break;
                        }
                    }
                } else if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                }
            }
        }
        return i;
    }
}
