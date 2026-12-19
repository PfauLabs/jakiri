package demo;

public class App {
    private int writtenOnly = 0;

    public static void main(String[] args) {
        new App().run();
    }

    void run() {
        writtenOnly = 42;
        try {
            risky();
        } catch (Exception e) {
        }
    }

    void risky() throws Exception {}

    void deadHelper() {}
}
