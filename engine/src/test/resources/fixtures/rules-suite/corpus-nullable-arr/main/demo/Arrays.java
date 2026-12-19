package demo;

import org.jspecify.annotations.Nullable;

public class Arrays {
    static @Nullable String[] elementsCanBeNull() {
        return new @Nullable String[] {"a", null};
    }

    public static void main(String[] args) {
        System.out.println(elementsCanBeNull().length);
    }
}
