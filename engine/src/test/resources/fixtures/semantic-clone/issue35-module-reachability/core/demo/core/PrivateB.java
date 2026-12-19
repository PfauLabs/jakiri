package demo.core;

public class PrivateB {
    private static int mixPair(int left, int right) {
        var x = left * 31 + right;
        var y = x ^ (x >>> 16);
        var z = y * 17;
        return Math.abs(z);
    }

    public static int run(int a, int b) {
        return mixPair(a, b);
    }
}
