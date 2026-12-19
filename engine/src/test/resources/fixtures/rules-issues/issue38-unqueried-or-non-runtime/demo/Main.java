package demo;

public class Main {
    public static void main(String[] args) {
        var g = new Greeter();
        g.live();
        for (var m : g.getClass().getDeclaredMethods()) {
            if (m.getDeclaredAnnotation(ClassRetainedAction.class) != null) {
                System.out.println(m.getName());
            }
        }
    }
}
