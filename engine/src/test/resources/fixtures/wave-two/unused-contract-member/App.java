package demo;

interface Store {
    void save(String v);

    void flush();
}

class DiskStore implements Store {
    @Override
    public void save(String v) {}

    @Override
    public void flush() {}
}

interface Plugin {
    void start();

    void stop();
}

class MetricsPlugin implements Plugin {
    @Override
    public void start() {}

    @Override
    public void stop() {}
}

public class App {
    public static void main(String[] args) {
        DiskStore ds = new DiskStore();
        Store s = ds;
        s.save("x");
        ds.flush(); // only called on concrete class, never through Store

        MetricsPlugin mp = new MetricsPlugin();
        mp.start();
        mp.stop();
    }
}
