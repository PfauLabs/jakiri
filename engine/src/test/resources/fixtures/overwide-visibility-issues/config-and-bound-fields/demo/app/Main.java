package demo.app;

import demo.cfg.ConfigDriver;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(new ConfigDriver().run());
    }
}
