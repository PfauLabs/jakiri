package demo;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class Main {
    static final class Account {
        private final Bank bank;
        private int sum;

        Account(Bank bank) {
            this.bank = bank;
        }

        synchronized void add(int amount) {
            sum += amount;
            bank.changed(); // bad
        }

        synchronized int sum() {
            return sum;
        }
    }

    static final class Bank {
        private final Account account = new Account(this);
        private int changes;

        synchronized void changed() {
            changes++;
        }

        synchronized int total() {
            return account.sum() + changes;
        }
    }

    static final class Ordered {
        private final Object first = new Object();
        private final Object second = new Object();

        void one() {
            synchronized (first) {
                synchronized (second) {
                    System.out.println(1);
                }
            }
        }

        void two() {
            synchronized (first) {
                System.out.println(2);
            }
            synchronized (second) {
                System.out.println(3);
            }
        }
    }

    /// The worker of the executor holds neither lock when it starts `run`.
    static final class Scheduled {
        private final Object lock = new Object();
        private final Object running = new Object();
        private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);
        private int runs;

        void start() {
            synchronized (lock) {
                plan(this::schedule);
            }
        }

        private void plan(Consumer<Runnable> scheduling) {
            scheduling.accept(() -> run());
        }

        private void schedule(Runnable command) {
            executor.schedule(command, 1, TimeUnit.MILLISECONDS);
        }

        private void run() {
            synchronized (running) {
                finished();
            }
        }

        private void finished() {
            synchronized (lock) {
                runs++;
            }
        }
    }

    /// `start` holds the lock while the command runs.
    static final class Now {
        private final Object lock = new Object();
        private final Object running = new Object();
        private int runs;

        void start() {
            synchronized (lock) {
                plan(this::now);
            }
        }

        private void plan(Consumer<Runnable> scheduling) {
            scheduling.accept(() -> run());
        }

        private void now(Runnable command) {
            command.run();
        }

        private void run() {
            synchronized (running) { // bad
                finished();
            }
        }

        private void finished() {
            synchronized (lock) {
                runs++;
            }
        }
    }

    /// One of the two ways is enough.
    static final class Both {
        private final Object lock = new Object();
        private final Object running = new Object();
        private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);
        private int runs;

        void start() {
            synchronized (lock) {
                plan(this::now);
                plan(executor::execute);
            }
        }

        private void plan(Consumer<Runnable> scheduling) {
            scheduling.accept(() -> run());
        }

        private void now(Runnable command) {
            command.run();
        }

        private void run() {
            synchronized (running) { // bad
                finished();
            }
        }

        private void finished() {
            synchronized (lock) {
                runs++;
            }
        }
    }

    /// The queue only keeps the task.
    static final class Queued {
        private final Object lock = new Object();
        private final Object running = new Object();
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private int runs;

        void start() {
            synchronized (lock) {
                tasks.add(() -> run());
            }
        }

        private void run() {
            synchronized (running) {
                finished();
            }
        }

        private void finished() {
            synchronized (lock) {
                runs++;
            }
        }
    }

    public static void main(String[] args) {
        var bank = new Bank();
        bank.account.add(1);
        System.out.println(bank.total());
        new Ordered().one();
        new Ordered().two();
        new Scheduled().start();
        new Now().start();
        new Both().start();
        new Queued().start();
    }
}
