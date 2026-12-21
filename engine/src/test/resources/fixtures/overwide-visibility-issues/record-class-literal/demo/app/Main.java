package demo.app;

import demo.api.RecordDriver;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(new RecordDriver().run());
    }
}
