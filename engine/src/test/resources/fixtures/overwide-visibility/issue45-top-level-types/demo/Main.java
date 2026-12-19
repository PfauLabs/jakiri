package demo;

import demo.api.Service;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(Service.create().run());
    }
}
