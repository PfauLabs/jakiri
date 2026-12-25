package demo;

import java.util.*;
import java.util.concurrent.*;

public final class Main {
    private final List<String> items = new ArrayList<>();
    private final List<String> safe = new CopyOnWriteArrayList<>();

    void drop(String item) {
        items.remove(item);
    }

    void dropSafe(String item) {
        safe.remove(item);
    }

    void cleanUp() {
        for (var item : items) {
            if (item.isEmpty()) {
                drop(item); // bad
            }
        }
        for (var item : items) {
            if (item.isBlank()) {
                drop(item);
                break;
            }
        }
        for (var item : new ArrayList<>(items)) {
            drop(item);
        }
        for (var item : safe) {
            dropSafe(item);
        }
    }

    public static void main(String[] args) {
        var main = new Main();
        main.items.addAll(List.of(args));
        main.safe.addAll(List.of(args));
        main.cleanUp();
    }
}
