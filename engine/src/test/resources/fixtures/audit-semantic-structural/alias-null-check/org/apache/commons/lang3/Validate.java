package org.apache.commons.lang3;

public final class Validate {
    private Validate() {}

    public static <T> T notNull(T object, String message) {
        if (object == null) {
            throw new NullPointerException(message);
        }
        return object;
    }
}
