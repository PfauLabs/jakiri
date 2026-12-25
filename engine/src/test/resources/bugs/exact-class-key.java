package demo;

import java.util.*;

public final class Main {
    static class User {}
    static final class Admin extends User {}
    static final class Group {}

    private static final Map<Class<?>, String> LABELS = new HashMap<>();
    private static final Map<Class<?>, String> ALL = Map.of(User.class, "user", Admin.class, "admin");

    static {
        LABELS.put(User.class, "user");
        LABELS.put(Group.class, "group");
    }

    static String label(Object value) {
        return LABELS.get(value.getClass()); // bad
    }

    static String any(Object value) {
        return ALL.get(value.getClass());
    }

    public static void main(String[] args) {
        System.out.println(label(new Admin()) + label(new Group()) + any(new User()));
    }
}
