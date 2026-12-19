package demo.app;

import demo.store.Store;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(new Store().describe(args));
    }
}
