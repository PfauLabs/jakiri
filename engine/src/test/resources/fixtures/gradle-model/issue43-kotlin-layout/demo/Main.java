package demo;

import demo.util.Labels;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(Labels.format(args.length > 0 ? args[0] : "ok"));
    }
}
