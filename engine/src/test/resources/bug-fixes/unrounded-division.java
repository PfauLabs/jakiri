package demo;

import java.math.BigDecimal;

public final class Main {
    static BigDecimal share(BigDecimal total, int people) {
        return total.divide(BigDecimal.valueOf(people)).abs();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(share(BigDecimal.ONE, 3));
    }
}
// fixed:
package demo;

import java.math.BigDecimal;
import java.math.MathContext;

public final class Main {
    static BigDecimal share(BigDecimal total, int people) {
        return total.divide(BigDecimal.valueOf(people), MathContext.DECIMAL128).abs();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(share(BigDecimal.ONE, 3));
    }
}
