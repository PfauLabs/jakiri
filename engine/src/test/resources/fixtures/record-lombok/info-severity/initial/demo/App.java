package demo;

public class App {
    public static void main(String[] args) {
        System.out.println(HttpRequest.builder().url("u").timeout(5).build().describe());
    }
}
