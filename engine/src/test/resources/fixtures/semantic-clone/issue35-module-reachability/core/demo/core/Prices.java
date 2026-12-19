package demo.core;

public class Prices {
    public static String fmt(int cents, String cur) {
        var whole = cents / 100;
        var rem = Math.abs(cents % 100);
        var pad = rem < 10 ? "0" + rem : String.valueOf(rem);
        return whole + "." + pad + " " + cur;
    }
}
