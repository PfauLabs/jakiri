package demo;

import java.util.*;

public final class Main {
    static final class Point {
        final int x;

        Point(int x) {
            this.x = x;
        }
    }

    record Cell(int x) {}

    static final class Key {
        final int x;

        Key(int x) {
            this.x = x;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && k.x == x;
        }

        @Override
        public int hashCode() {
            return x;
        }
    }

    static String find(Map<Point, String> names, int x) {
        return names.get(new Point(x)); // bad
    }

    static boolean has(List<Point> points, Point point) {
        return points.contains(point);
    }

    static String others(Map<Cell, String> cells, Map<Key, String> keys, int x) {
        return cells.get(new Cell(x)) + keys.get(new Key(x));
    }

    public static void main(String[] args) {
        System.out.println(find(Map.of(), 1) + has(List.of(), new Point(1)) + others(Map.of(), Map.of(), 1));
    }
}
