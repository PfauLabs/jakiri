package demo.app;

import demo.store.Reader;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        Reader reader = new Reader();
        System.out.println(reader.count(args));
    }
}
