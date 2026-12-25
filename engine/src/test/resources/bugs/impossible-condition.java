package demo;

import java.io.*;
import java.nio.file.*;

public final class Main {
    enum Kind { A, B, C }

    static int size(Kind kind) {
        if (kind == Kind.A) {
            return 1;
        }
        System.out.println(kind);
        if (kind == Kind.A) { // bad
            return 2;
        }
        return kind == Kind.B ? 3 : 4;
    }

    static String describe(Exception e) {
        if (e instanceof IOException) {
            return "io";
        }
        if (e instanceof NoSuchFileException) { // bad
            return "missing";
        }
        return e instanceof IllegalStateException ? "state" : "other";
    }

    static boolean isAscii(char c) {
        return c >= 0 && c <= 127;
    }

    static boolean isLetter(char c) {
        if (c >= 0 && c <= 127) {
            return Character.isLetter(c);
        }
        return false;
    }

    static String count(int[] numbers) {
        var n = numbers.length;
        if (n >= 0) { // bad
            return n == 1 ? "one" : "many";
        }
        return "none";
    }

    static int nothing(int x) {
        return 0;
    }

    static final class Consent {
        private Kind kind = Kind.A;

        void ask() {
            synchronized (this) {
                if (kind != Kind.A) {
                    return;
                }
            }
            synchronized (this) {
                if (kind == Kind.A) {
                    kind = Kind.B;
                }
            }
        }
    }

    static int count;

    static void work() {
        count++;
    }

    public static void main(String[] args) {
        System.out.println(count(new int[1]) + isAscii('a') + isLetter('b'));
        var n = args.length;
        if (n < 0) { // bad
            System.out.println("negative");
        }
        var letters = "abc".length();
        if (letters < 0 || letters >= args.length) {
            return;
        }
        var delta = nothing(n);
        if (delta != 0) { // bad
            System.out.println(delta);
        }
        count = 0;
        work();
        if (count == 0) {
            System.out.println("nothing done");
        }
        for (var i = 1; i <= 3; i++) {
            if (i == 3) {
                break;
            }
        }
        var consent = new Consent();
        consent.ask();
        assert n >= 0;
        while (true) {
            if (n > 3) {
                break;
            }
            n++;
        }
        System.out.println(size(Kind.C) + describe(new IOException()));
    }
}
