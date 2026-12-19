package demo;

public class Greeter {
    public void greet() {
        deliver("hello");
    }

    public void deliver(String text) {
        System.out.println(text);
    }

    public static Greeter silent() {
        return new Greeter() {
            @Override
            public void deliver(String text) {}
        };
    }
}
