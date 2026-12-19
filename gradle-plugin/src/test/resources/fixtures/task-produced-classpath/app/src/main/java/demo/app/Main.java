package demo.app;

import demo.lib.Format;
import demo.mapped.Suffix;
import demo.vendor.Greeter;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        var greeting = new Greeter().greet(args.length > 0 ? args[0] : "world");
        System.out.println(Format.wrap(new Suffix().append(greeting)));
    }
}
