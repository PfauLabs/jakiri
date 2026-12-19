package demo.app;

import demo.vendor.Greeter;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(new Greeter().greet(args.length > 0 ? args[0] : "world"));
    }
}
