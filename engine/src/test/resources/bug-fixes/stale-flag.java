package demo;

public final class Main {
    static final class Worker implements Runnable {
        private boolean isRunning = true;

        @Override
        public void run() {
            while (isRunning) {
                Thread.onSpinWait();
            }
        }

        void stop() {
            isRunning = false;
        }
    }

    public static void main(String[] args) throws Exception {
        var worker = new Worker();
        new Thread(worker).start();
        worker.stop();
    }
}
// fixed:
package demo;

public final class Main {
    static final class Worker implements Runnable {
        private volatile boolean isRunning = true;

        @Override
        public void run() {
            while (isRunning) {
                Thread.onSpinWait();
            }
        }

        void stop() {
            isRunning = false;
        }
    }

    public static void main(String[] args) throws Exception {
        var worker = new Worker();
        new Thread(worker).start();
        worker.stop();
    }
}
