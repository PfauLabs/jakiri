package demo;

public interface Gateway {
    String fetch();

    int status();
}

class GatewayImpl implements Gateway {
    public String fetch() {
        return "ok";
    }

    public int status() {
        return 200;
    }
}

interface ClockPort {
    long now();

    void tick();
}

class ClockPortImpl implements ClockPort {
    public long now() {
        return 1L;
    }

    public void tick() {}
}

interface UnmockedPort {
    String id();

    int count();
}

class UnmockedPortImpl implements UnmockedPort {
    public String id() {
        return "x";
    }

    public int count() {
        return 1;
    }
}

class App {
    public static void main(String[] args) {
        Gateway g = new GatewayImpl();
        g.fetch();
        ClockPort c = new ClockPortImpl();
        c.now();
        UnmockedPort u = new UnmockedPortImpl();
        u.id();
    }
}
