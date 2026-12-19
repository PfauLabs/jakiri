package demo;

import java.util.List;

public class App {
    public static void main(String[] args) {
        var p = new Point(1, List.of("a"));
        var p2 = new Point(2);
        var pair = new Pair("l", "r");
        System.out.println(p.getX() + p.getTags().size() + p2.getX() + pair.left + pair.right);
    }
}
