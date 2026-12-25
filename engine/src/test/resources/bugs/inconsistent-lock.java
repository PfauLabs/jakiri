package demo;

public final class Main {
    private int balance;
    private int visits;

    Main() {
        load();
    }

    private void load() {
        balance = 5;
    }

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

    synchronized void addAll(java.util.List<Integer> amounts) {
        amounts.forEach(a -> put(a));
    }

    private void put(int amount) {
        balance += amount;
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
        main.addAll(java.util.List.of(1));
        System.out.println(main.balance());
    }
}
