package demo;

import java.util.List;
import java.util.Objects;

public class Point {
    private final int x;
    private final List<String> tags;

    public Point(int x, List<String> tags) {
        if (x < 0) {
            throw new IllegalArgumentException("x");
        }
        this.x = x;
        this.tags = List.copyOf(Objects.requireNonNull(tags));
    }

    public Point(int x) {
        this(x, List.of());
    }

    public int getX() {
        return x;
    }

    public List<String> getTags() {
        return tags;
    }
}
