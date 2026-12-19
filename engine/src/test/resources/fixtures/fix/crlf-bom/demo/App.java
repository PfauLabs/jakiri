package demo;

public class App {
    private int deadCounter = 0;

    // jakiri-ignore[unwired-code]: stale comment
    public static void main(String[] args) {
        new App().run("hi");
    }

    void run(@Nullable String msg) {
        deadCounter = 1;
        System.out.println(msg);
    }
}
