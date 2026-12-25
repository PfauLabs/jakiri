package demo;

import java.util.List;

public final class Main {
    static List<String> names() {
        return List.of("a", "b");
    }

    public static void main(String[] args) throws Exception {
        var names = names();
        names.add("c");
        System.out.println(names);
    }
}
// fixed:
package demo;

import java.util.ArrayList;
import java.util.List;

public final class Main {
    static List<String> names() {
        return List.of("a", "b");
    }

    public static void main(String[] args) throws Exception {
        var names = new ArrayList<>(names());
        names.add("c");
        System.out.println(names);
    }
}
