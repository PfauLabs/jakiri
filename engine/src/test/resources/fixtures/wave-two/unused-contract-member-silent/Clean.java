package demo;

import java.util.List;

interface Named extends AutoCloseable {
    String name();

    @Override
    void close();
}

class Item implements Named {
    @Override
    public String name() {
        return "ok";
    }

    @Override
    public void close() {}
}

public class Clean {
    public static void main(String[] args) {
        List<Named> items = List.of(new Item());
        items.stream().map(Named::name).forEach(System.out::println);
    }
}
