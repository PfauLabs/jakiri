package demo;

public class App {
    public static void main(String[] args) {
        Filter a = new TagFilter();
        Filter b = new NameFilter();
        System.out.println(a.matches("a:bc") + " " + b.matches("x:yz"));
        System.out.println(a.rewrite("a b") + " " + b.rewrite("c d"));
    }
}
