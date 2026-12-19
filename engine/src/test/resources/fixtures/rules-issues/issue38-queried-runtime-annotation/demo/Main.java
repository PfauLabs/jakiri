package demo;

public class Main {
    public static void main(String[] args) throws Exception {
        System.out.println(new Dispatcher().dispatch(new Greeter(), "hello", "world"));
    }
}
