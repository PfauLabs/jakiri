package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.function.Consumer;
import lombok.experimental.UtilityClass;

/**
 * Extracts fully qualified type names referenced inside erased and generic {@link TypeFact}
 * signatures (skipping embedded {@code TYPE_USE} annotations and wildcard keywords).
 */
@UtilityClass
public final class TypeNames {

    public static void collectTypeNames(TypeFact type, Consumer<String> out) {
        if (type == null) {
            return;
        }
        var base = stripArraySuffix(type.fqName());
        if (base != null && !base.isEmpty()) {
            out.accept(base);
        }
        var raw = type.rawText();
        if (raw == null || raw.isEmpty() || raw.equals(type.fqName())) {
            return;
        }
        extractReferencedTypeNames(raw, out);
    }

    public static String stripArraySuffix(String fqName) {
        if (fqName == null) {
            return null;
        }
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
                var start = i++;
                while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.')) {
                    i++;
                }
                var token = raw.substring(start, i);
                if (!token.equals("extends") && !token.equals("super")) {
                    out.accept(token);
                }
            } else {
                i++;
            }
        }
    }

    private static int skipTypeUseAnnotation(String raw, int i, int len) {
        i++;
        while (i < len && (Character.isJavaIdentifierPart(raw.charAt(i)) || raw.charAt(i) == '.')) {
            i++;
        }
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
