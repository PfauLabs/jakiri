package demo;

import java.io.Serializable;

public class Main implements Serializable {
    private static final long serialVersionUID = 1L;

    private Main() {}

    public static void main(String[] args) {
        Live.go();
        Mode.values();
    }

    @SuppressWarnings("unused")
    static void keptBySuppress() {}
}
