package demo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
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

    /** Caches that the code fills on its own. */
    static class Rates {
        enum Kind { BUY, SELL }

        record Account(String id, String currency) {
            String getId() { return id; }
            String getCurrency() { return currency; }
        }

        record Pair(String product, String currency) {}

        interface Client {
            String load(String name);
        }

        private final Map<Object, String> cache = new ConcurrentHashMap<>();
        private final Client client;
        private String prefix = "";

        Rates(Client client) {
            this.client = client;
        }

        String rate(String product, String currency) {
            return cache.computeIfAbsent(product, p -> client.load(p + currency)); // bad
        }

        String both(String product, String currency) {
            return cache.computeIfAbsent(new Pair(product, currency), p -> client.load(product + currency));
        }

        /** The supplier of the first caller answers for all of them. */
        String supplied(String product, Supplier<String> source) {
            return cache.computeIfAbsent(product, p -> source.get()); // bad
        }

        String first(String user) {
            return supplied("a", () -> client.load(user));
        }

        String second() {
            return supplied("a", () -> "none");
        }

        /** An account has one currency. */
        String ofAccount(String id, String currency) {
            return cache.computeIfAbsent(id, i -> client.load(i + currency));
        }

        String account(Account account) {
            return ofAccount(account.getId(), account.getCurrency());
        }

        /** The kind says which text it is. */
        String ofKind(Kind kind, String text) {
            return cache.computeIfAbsent(kind, k -> client.load(k + text));
        }

        String kind(Kind kind) {
            return ofKind(kind, client.load(kind.name()));
        }

        /** The map belongs to the caller. */
        static String through(Map<Object, String> own, String product, Client client) {
            return own.computeIfAbsent(product, p -> client.load(product));
        }

        /** Each caller hands over the same client. */
        String with(String product, Client other) {
            return cache.computeIfAbsent(product, p -> other.load(product));
        }

        String withOwn(String product) {
            return with(product, client);
        }

        String fixed(String product, String suffix) {
            return cache.computeIfAbsent(product, p -> client.load(p + suffix));
        }

        String withFixed(String product) {
            return fixed(product, ".json");
        }

        /** Only one currency gets to the cache. */
        String compared(String product, String currency) {
            if (!currency.equals("EUR")) {
                return client.load(product + currency);
            }
            return cache.computeIfAbsent(product, p -> client.load(p + currency));
        }

        interface Request {
            String product();
            Account payer();
        }

        /** Only a part of the settings gets into the key, and nothing of the account that they belong to. */
        String partly(String settings, Account payer) {
            return cache.computeIfAbsent(settings.isEmpty(), k -> client.load(payer.getCurrency())); // bad
        }

        String pay(Request request) {
            return partly(settingsOf(request.payer()), request.payer());
        }

        private String settingsOf(Account account) {
            return client.load(account.getId());
        }

        /** The settings of an account, under its number. */
        String token(Account account, String settings) {
            return cache.computeIfAbsent(account.getId(), k -> client.load(settings));
        }

        String request(Request request) {
            return token(request.payer(), settingsOf(request.payer()));
        }

        String all(String product, String currency, Account account) {
            return rate(product, currency) + both(product, currency) + first(currency) + second() + account(account)
                    + kind(Kind.BUY) + through(cache, product, client) + withOwn(product) + withFixed(product)
                    + compared(product, currency) + prefix + pay(null) + request(null);
        }
    }

    public static void main(String[] args) {
        System.out.println(new Rates(n -> n).all(args[0], args[1], new Rates.Account(args[0], args[1])));
        var prices = new Prices();
        System.out.println(prices.price("a", "b") + prices.complete("a", "b") + prices.standard("a", "b")
                + prices.unused("a", "b"));
    }
}
