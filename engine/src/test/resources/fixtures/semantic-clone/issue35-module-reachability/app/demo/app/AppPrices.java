package demo.app;

public class AppPrices {
    static String fmtLocal(int amount, String currency) {
        var major = amount / 100;
        var minor = Math.abs(amount % 100);
        var frac = minor < 10 ? "0" + minor : String.valueOf(minor);
        return major + "." + frac + " " + currency;
    }

    public static void main(String[] args) {
        System.out.println(demo.core.Prices.fmt(105, "USD"));
        System.out.println(fmtLocal(205, "EUR"));
        System.out.println(demo.core.PrivateA.run(1, 2) + demo.core.PrivateB.run(3, 4));
    }
}
