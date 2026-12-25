package demo;

import java.util.*;

public final class Main {
    record Price(long cents) {
        Price plus(Price other) {
            return new Price(cents + other.cents);
        }

        Price check() {
            if (cents < 0) {
                throw new IllegalStateException();
            }
            return new Price(cents);
        }
    }

    static final class Counter implements Iterator<Integer> {
        private int at;

        @Override public boolean hasNext() {
            at++;
            return at < 9;
        }

        @Override public Integer next() {
            return at + 1;
        }
    }

    interface Hook {
        default Hook touch() {
            return this;
        }
    }

    public static void main(String[] args) {
        var sum = new Price(1);
        sum.plus(new Price(2)); // bad
        sum.check();
        sum = sum.plus(new Price(3));
        new Counter().next();
        new Hook() {}.touch();
        try {
            sum.plus(sum);
        } catch (ArithmeticException e) {
            System.err.println(e);
        }
        System.out.println(sum);
    }
}
