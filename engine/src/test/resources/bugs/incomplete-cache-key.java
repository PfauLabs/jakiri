package demo;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

public final class Main {
    @Service
    static class Prices {
        @Cacheable(value = "prices", key = "#product")
        public String price(String product, String currency) { // bad
            return product + currency;
        }

        @Cacheable(value = "prices", key = "#product + #currency")
        public String complete(String product, String currency) {
            return product + currency;
        }

        @Cacheable("prices")
        public String standard(String product, String currency) {
            return product + currency;
        }

        @Cacheable(value = "prices", key = "#p0")
        public String unused(String product, String ignored) {
            return product;
        }
    }

    public static void main(String[] args) {
        var prices = new Prices();
        System.out.println(prices.price("a", "b") + prices.complete("a", "b") + prices.standard("a", "b")
                + prices.unused("a", "b"));
    }
}
