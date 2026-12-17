package io.pfaulabs.jakiri.semantic;

import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Pure JVM internal-name and field/method descriptor parser producing {@link SymbolKeys}-compatible
 * type names and parameter signatures.
 */
@UtilityClass
class JvmDescriptors {
    record MethodDescriptor(String paramsCsv, List<String> referencedInternals, String returnInternal) {}

    String unwrapClassInternalName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.charAt(0) == '[' ? parseFieldTypeInternal(raw) : raw;
    }

    String internalToFqName(String internal) {
        return internal.replace('/', '.').replace('$', '.');
    }

    String internalPackage(String internal) {
        var slash = internal.lastIndexOf('/');
        return slash >= 0 ? internal.substring(0, slash).replace('/', '.') : "";
    }

    String parseFieldTypeInternal(String desc) {
        var i = 0;
        while (i < desc.length() && desc.charAt(i) == '[') {
            i++;
        }
        if (i < desc.length() && desc.charAt(i) == 'L') {
            var semi = desc.indexOf(';', i + 1);
            if (semi > i + 1) {
                return desc.substring(i + 1, semi);
            }
        }
        return null;
    }

    MethodDescriptor parseMethodDescriptor(String desc) {
        if (desc.isEmpty() || desc.charAt(0) != '(') {
            return null;
        }
        var i = 1;
        var params = new StringBuilder();
        var refs = new ArrayList<String>();
        var count = 0;

        while (i < desc.length() && desc.charAt(i) != ')') {
            var dims = 0;
            while (i < desc.length() && desc.charAt(i) == '[') {
                dims++;
                i++;
            }
            if (i >= desc.length()) {
                return null;
            }
            var c = desc.charAt(i++);
            String base;
            if (c == 'L') {
                var semi = desc.indexOf(';', i);
                if (semi <= i) {
                    return null;
                }
                var internal = desc.substring(i, semi);
                i = semi + 1;
                refs.add(internal);
                base = internalToFqName(internal);
            } else {
                base = primitiveTypeName(c);
                if (base == null) {
                    return null;
                }
            }
            if (count++ > 0) {
                params.append(',');
            }
            params.append(base);
            for (var d = 0; d < dims; d++) {
                params.append("[]");
            }
        }

        if (i >= desc.length() || desc.charAt(i) != ')') {
            return null;
        }
        i++; // skip ')'
        var retDims = 0;
        while (i < desc.length() && desc.charAt(i) == '[') {
            retDims++;
            i++;
        }
        if (i >= desc.length()) {
            return null;
        }
        String returnInternal = null;
        if (desc.charAt(i) == 'L') {
            var semi = desc.indexOf(';', i + 1);
            if (semi <= i + 1) {
                return null;
            }
            var internal = desc.substring(i + 1, semi);
            refs.add(internal);
            if (retDims == 0) {
                returnInternal = internal;
            }
        }
        return new MethodDescriptor(params.toString(), refs, returnInternal);
    }

    private static String primitiveTypeName(char code) {
        return switch (code) {
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'D' -> "double";
            case 'F' -> "float";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'S' -> "short";
            case 'Z' -> "boolean";
            default -> null;
        };
    }
}
