package demo;

public final class Main {
    interface Pool {
        void start();

        void stop();

        boolean isStopped();

        boolean isStopping();

        int size();
    }

    record Wrapper(Pool pool) implements Pool {
        @Override
        public void start() {
            pool.start();
        }

        @Override
        public void stop() {
            pool.stop();
        }

        @Override
        public boolean isStopped() {
            return pool.isStopped();
        }

        @Override
        public boolean isStopping() {
            return pool.isStopped();
        }

        @Override
        public int size() {
            return pool.size();
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(new Wrapper(null).isStopping());
    }
}
// fixed:
package demo;

public final class Main {
    interface Pool {
        void start();

        void stop();

        boolean isStopped();

        boolean isStopping();

        int size();
    }

    record Wrapper(Pool pool) implements Pool {
        @Override
        public void start() {
            pool.start();
        }

        @Override
        public void stop() {
            pool.stop();
        }

        @Override
        public boolean isStopped() {
            return pool.isStopped();
        }

        @Override
        public boolean isStopping() {
            return pool.isStopping();
        }

        @Override
        public int size() {
            return pool.size();
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(new Wrapper(null).isStopping());
    }
}
