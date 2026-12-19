package demo.api;

import java.util.Map;

public final class Service {
    private Service() {}

    public static Service create() {
        return new Service();
    }

    public int run() {
        return helper().size() + table().get("a").value();
    }

    public Helper helper() {
        return new Helper(2);
    }

    public Map<String, Entry> table() {
        return Map.of("a", new Entry(3));
    }
}
