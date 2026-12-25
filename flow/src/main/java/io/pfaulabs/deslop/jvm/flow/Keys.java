package io.pfaulabs.deslop.jvm.flow;

import lombok.experimental.UtilityClass;

/**
 * Takes keys apart: {@code com.example.Cart#add(java.lang.String)} for a method and {@code com.example.Cart#items} for a
 * field. A class that is declared in a method has the key of that method in its own name.
 */
@UtilityClass
public final class Keys {
    /** The class, or an empty string for a key without a member. */
    public static String owner(String key) {
        return key.substring(0, Math.max(0, hash(key)));
    }

    /** The method with its parameters, or the field. */
    public static String member(String key) {
        return key.substring(hash(key) + 1);
    }

    /** The bare name of the method or field. */
    public static String name(String key) {
        var member = member(key);
        var end = member.indexOf('(');
        return end < 0 ? member : member.substring(0, end);
    }

    /** The place of the last {@code #} that is not in the parameters of a method. */
    private static int hash(String key) {
        var depth = 0;
        var found = -1;
        for (var i = 0; i < key.length(); i++) {
            switch (key.charAt(i)) {
                case '(' -> depth++;
                case ')' -> depth--;
                case '#' -> found = depth == 0 ? i : found;
                default -> {
                    // Part of a name.
                }
            }
        }
        return found;
    }
}
