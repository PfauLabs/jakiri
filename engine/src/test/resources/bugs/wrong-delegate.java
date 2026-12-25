package demo;

public final class Main {
    interface Pool {
        void start();
        void stop();
        boolean isStopping();
        boolean isStopped();
        int getSize();
        int size();
        String name();
    }

    record Wrapper(Pool pool) implements Pool {
        @Override public void start() { pool.start(); }
        @Override public void stop() { pool.stop(); }
        @Override public boolean isStopping() { return pool.isStopped(); } // bad
        @Override public boolean isStopped() { return pool.isStopped(); }
        @Override public int getSize() { return pool.size(); }
        @Override public int size() { return pool.size(); }
        @Override public String name() { return pool.name(); }
    }

    static final class Simple implements Pool {
        @Override public void start() { System.out.println("start"); }
        @Override public void stop() { System.out.println("stop"); }
        @Override public boolean isStopping() { return false; }
        @Override public boolean isStopped() { return true; }
        @Override public int getSize() { return 1; }
        @Override public int size() { return 1; }
        @Override public String name() { return "simple"; }
    }

    public static void main(String[] args) {
        var pool = new Wrapper(new Simple());
        pool.start();
        pool.stop();
        System.out.println(pool.name() + pool.size() + pool.getSize() + pool.isStopped() + pool.isStopping());
    }
}
