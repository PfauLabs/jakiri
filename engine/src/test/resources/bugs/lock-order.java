package demo;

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

    public static void main(String[] args) {
        var bank = new Bank();
        bank.account.add(1);
        System.out.println(bank.total());
        new Ordered().one();
        new Ordered().two();
    }
}
