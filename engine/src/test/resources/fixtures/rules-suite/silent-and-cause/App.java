package demo;

import java.io.IOException;

public class App {
    static void bad() {
        try {
            Thread.sleep(1);
        } catch (InterruptedException e) {
            System.err.println(e);
        }
        try {
            throw new IOException("disk");
        } catch (IOException e) {
            throw new IllegalStateException("failed: " + e.getMessage());
        }
    }

    static Integer tryParse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static void main(String[] args) {
        bad();
        tryParse("123");
    }
}
