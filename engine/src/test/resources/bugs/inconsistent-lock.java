package demo;

public final class Main {
    private int balance;
    private int visits;

    synchronized void add(int amount) {
        balance += amount;
        log();
    }

    synchronized void take(int amount) {
        balance -= amount;
    }

    synchronized int balance() {
        return balance;
    }

    void reset() {
        balance = 0; // bad
    }

    private void log() {
        visits++;
    }

    void later() {
        new Thread(() -> {
            synchronized (this) {
                balance++;
            }
        }).start();
    }

    public static void main(String[] args) {
        var main = new Main();
        main.add(1);
        main.take(1);
        main.reset();
        main.later();
        System.out.println(main.balance());
    }
}
