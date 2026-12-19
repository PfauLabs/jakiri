package demo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Stats {
    static double medianOfLongs(List<Long> values) {
        var sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();
        return n % 2 == 1
                ? sorted.get(n / 2)
                : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
    }

    static double medianOfDoubles(List<Double> values) {
        var sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();
        return n % 2 == 1
                ? sorted.get(n / 2)
                : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
    }

    static <T extends Comparable<T>> T firstSortedA(List<T> items) {
        var copy = new ArrayList<>(items);
        Collections.sort(copy);
        int mid = copy.size() / 2;
        return copy.get(mid);
    }

    static <E extends Comparable<E>> E firstSortedB(List<E> elems) {
        var copy = new ArrayList<>(elems);
        Collections.sort(copy);
        int mid = copy.size() / 2;
        return copy.get(mid);
    }

    public static void main(String[] args) {
        System.out.println(medianOfLongs(List.of(1L, 3L, 2L)));
        System.out.println(medianOfDoubles(List.of(1.0, 3.0, 2.0)));
        System.out.println(firstSortedA(List.of("b", "a", "c")));
        System.out.println(firstSortedB(List.of("b", "a", "c")));
    }
}
