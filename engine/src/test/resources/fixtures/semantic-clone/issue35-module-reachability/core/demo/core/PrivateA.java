package demo.core;

public class PrivateA {
    private static int hashPair(int a, int b) {
        var x = a * 31 + b;
        var y = x ^ (x >>> 16);
        var z = y * 17;
        return Math.abs(z);
    }

    public static int run(int a, int b) {
        return hashPair(a, b);
    }
}
