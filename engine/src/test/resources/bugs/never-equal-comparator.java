package demo;

import java.util.*;

public final class Main {
    record Item(String name, int price) {}

    static void sort(List<Item> items) {
        items.sort((a, b) -> a.price() > b.price() ? 1 : -1); // bad
        items.sort((a, b) -> a.price() == b.price() ? 0 : a.price() > b.price() ? 1 : -1);
        items.sort((a, b) -> Integer.compare(a.price(), b.price()));
        items.sort(Comparator.comparing(Item::name));
    }

    static final class ByName implements Comparator<Item> {
        @Override // bad
        public int compare(Item a, Item b) {
            if (a.name().length() < b.name().length()) {
                return -1;
            }
            return 1;
        }
    }

    static int sign(boolean isPositive) {
        return isPositive ? 1 : -1;
    }

    public static void main(String[] args) {
        var items = new ArrayList<Item>();
        sort(items);
        items.sort(new ByName());
        System.out.println(items + "" + sign(true));
    }
}
