package cart;

public class CartHelper {
    static String showTotal(int amount, String currency) {
        var major = amount / 100;
        var minor = Math.abs(amount % 100);
        var frac = minor < 10 ? "0" + minor : String.valueOf(minor);
        return major + "." + frac + " " + currency;
    }

    public static void main(String[] args) {
        System.out.println(billing.PriceFormatter.formatPrice(105, "USD"));
        System.out.println(showTotal(205, "EUR"));
    }
}
