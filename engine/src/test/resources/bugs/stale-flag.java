package demo;

public final class Main {
    static final class Worker implements Runnable {
        private boolean isRunning = true;
        private volatile boolean isSafe = true;
        private boolean isGuarded = true;
        private boolean isDone;

        @Override public void run() {
            while (isRunning) { // bad
                step();
            }
            while (isSafe) {
                step();
            }
            while (isGuarded()) {
                step();
            }
            while (!isDone) {
                isDone = true;
            }
        }

        private void step() {
            System.out.println("step");
        }

        synchronized boolean isGuarded() {
            return isGuarded;
        }

        synchronized void stop() {
            isRunning = false;
            isSafe = false;
            isGuarded = false;
        }
    }

    public static void main(String[] args) {
        var worker = new Worker();
        new Thread(worker).start();
        worker.stop();
    }
}
