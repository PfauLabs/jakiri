package demo.store;

import java.util.ArrayList;
import java.util.List;

public final class Reader {
    public int count(String[] args) {
        int total = 0;
        for (Entry entry : read(args)) {
            total += entry.size();
        }
        return total;
    }

    public List<Entry> read(String[] args) {
        List<Entry> result = new ArrayList<>();
        for (String arg : args) {
            result.add(new Entry(arg, arg.length()));
        }
        return result;
    }

    public record Entry(String name, int size) {}
}
