package demo.app;

import demo.web.SamePkgCaller;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(SamePkgCaller.exercise());
    }
}
