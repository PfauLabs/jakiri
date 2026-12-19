package billing;

public class PriceFormatter {
    public static String formatPrice(int cents, String unit) {
        var whole = cents / 100;
        var rem = Math.abs(cents % 100);
        var pad = rem < 10 ? "0" + rem : String.valueOf(rem);
        return whole + "." + pad + " " + unit;
    }
}
