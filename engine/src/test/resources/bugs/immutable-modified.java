package demo;

import java.util.*;
import java.util.stream.*;

public final class Main {
    private static final List<String> NAMES = List.of("a", "b");

    static List<String> names() {
        return NAMES.stream().filter(n -> !n.isEmpty()).toList();
    }

    static List<String> copy() {
        return new ArrayList<>(names());
    }

    static Map<String, String> settings() {
        return Map.of("a", "b");
    }

    static Object mask(Object value) {
        return value instanceof List<?> list ? list.stream().toList() : new HashMap<>((Map<?, ?>) value);
    }

    static List<String> none() {
        return Collections.emptyList();
    }

    static List<String> partsOf(String text) {
        if (text == null) {
            return List.of();
        }
        return new ArrayList<>(List.of(text.split(",")));
    }

    static List<String> partsAndMore(String text) {
        var parts = partsOf(text);
        parts.add("more");
        return parts;
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        System.out.println(partsAndMore("a,b"));
        names().add("c"); // bad
        copy().add("c");
        settings().put("c", "d"); // bad
        var here = args.length > 0 ? List.of("x") : new ArrayList<String>();
        here.add("y");
        Collections.<String>emptyList().clear();
        var none = none();
        for (var i = 0; i < none.size(); i++) {
            none.add("z");
        }
        ((Map<String, Object>) mask(new HashMap<>())).put("a", 1);
        System.out.println(names().contains("c"));
    }
}
