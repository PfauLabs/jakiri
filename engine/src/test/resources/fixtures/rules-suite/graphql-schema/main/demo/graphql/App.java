package demo.graphql;

public class App {
    public static void main(String[] args) {
        var l = new Listener("l1", new Listener.Pool("p1"), true, "t1");
        System.out.println(l.getName());
    }
}
