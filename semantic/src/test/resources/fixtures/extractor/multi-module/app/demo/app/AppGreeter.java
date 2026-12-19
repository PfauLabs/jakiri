package demo.app;

import demo.core.Greeter;

public class AppGreeter implements Greeter {
    public String greet(String who) {
        return "hi " + who;
    }

    public static void main(String[] args) {
        new AppGreeter().greet("world");
    }
}
