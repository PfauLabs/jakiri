package demo;

import java.io.IOException;

public class App {
    static void cases(int mode) {
        try {
            throw new IOException("a");
        } catch (IOException ignored) {
        }
        try {
            Thread.sleep(1);
        } catch (InterruptedException ignored) {
        }
        try {
            throw new IOException("b");
        } catch (IOException e) {
            System.err.println(e);
        }
        if (mode == 1) {
            try {
                throw new IllegalArgumentException("c");
            } catch (IllegalArgumentException e) {
                throw new RuntimeException(e);
            }
        } else {
            try {
                throw new IOException("d");
            } catch (IOException e) {
                var ex = new IllegalStateException("wrapped");
                ex.initCause(e);
                throw ex;
            }
        }
    }

    public static void main(String[] args) {
        cases(args.length);
    }
}
