package demo;

public class PublicLib {
    public static int compute(int x) {
        return helper(x);
    }

    public static int helper(int x) {
        return x + 1;
    }
}
