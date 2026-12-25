package demo;

import java.util.HashSet;
import java.util.Set;

public final class Main {
    private final Set<String> items = new HashSet<>();

    void clean() {
        for (var item : items) {
            if (item.isEmpty()) {
                drop(item);
            }
        }
    }

    private void drop(String item) {
        items.remove(item);
    }

    public static void main(String[] args) throws Exception {
        new Main().clean();
    }
}
// fixed:
package demo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

public final class Main {
    private final Set<String> items = new HashSet<>();

    void clean() {
        for (var item : new ArrayList<>(items)) {
            if (item.isEmpty()) {
                drop(item);
            }
        }
    }

    private void drop(String item) {
        items.remove(item);
    }

    public static void main(String[] args) throws Exception {
        new Main().clean();
    }
}
