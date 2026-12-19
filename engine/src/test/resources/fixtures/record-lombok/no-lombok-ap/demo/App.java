package demo;

public class App {
    public static void main(String[] args) {
        var f = new Form();
        f.setName("a");
        f.ping();
        System.out.println(Util.twice(1) + f.getName());
    }
}
