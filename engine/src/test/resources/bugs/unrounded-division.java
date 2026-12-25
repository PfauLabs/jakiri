package demo;

import java.math.*;

public final class Main {
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    static BigDecimal share(BigDecimal total, int people) {
        return total.divide(BigDecimal.valueOf(people)); // bad
    }

    static BigDecimal monthly(BigDecimal yearly) {
        return yearly.divide(TWELVE); // bad
    }

    static BigDecimal percent(BigDecimal value) {
        return value.divide(HUNDRED).add(value.divide(BigDecimal.TEN));
    }

    static final class Rate {
        private final BigDecimal rate;

        Rate(BigDecimal rate) {
            this.rate = rate;
        }

        Rate(Rate other) {
            this.rate = other.rate;
        }

        BigDecimal of(BigDecimal value) {
            return value.divide(rate); // bad
        }
    }

    static BigDecimal rounded(BigDecimal total, int people) {
        return total.divide(BigDecimal.valueOf(people), 2, RoundingMode.HALF_UP);
    }

    public static void main(String[] args) {
        System.out.println(new Rate(new Rate(HUNDRED)).of(HUNDRED));
        System.out.println(share(HUNDRED, 3).add(monthly(HUNDRED)).add(percent(HUNDRED)).add(rounded(HUNDRED, 3)));
    }
}
