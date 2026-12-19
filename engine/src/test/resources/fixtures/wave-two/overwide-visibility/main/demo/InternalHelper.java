package demo;

public class InternalHelper {
    public static int compute(int x) {
        return scale(x);
    }

    public static int scale(int x) {
        return x * 2;
    }
}
