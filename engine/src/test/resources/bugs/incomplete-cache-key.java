package demo;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Bean;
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
            Kind getKind() { return Kind.BUY; }
        }

        record Pair(String product, String currency) {}

        interface Client {
            String load(String name);
            default Optional<String> find(String name) { return Optional.of(name); }
            default Locale locale() { return Locale.ROOT; }
        }

        private final Map<Object, Object> cache = new ConcurrentHashMap<>();
        private final Client client;

        Rates(Client client) {
            this.client = client;
        }

        Object rate(String product, String currency) {
            return cache.computeIfAbsent(product, p -> client.load(p + currency)); // bad
        }

        Object both(String product, String currency) {
            return cache.computeIfAbsent(new Pair(product, currency), p -> client.load(product + currency));
        }

        Object text(String product, String currency) {
            return cache.computeIfAbsent(String.format("%s:%s", product, currency), p -> client.load(product + currency));
        }

        Object built(String product, String currency) {
            var key = new StringBuilder();
            key.append(product);
            key.append(currency);
            return cache.computeIfAbsent(key.toString(), p -> client.load(product + currency));
        }

        /** The supplier of the first caller answers for all of them. */
        Object supplied(String key, Supplier<Object> source) {
            return cache.computeIfAbsent(key, k -> source.get()); // bad
        }

        Object ofUser(String user) {
            return supplied("user", () -> client.load(user));
        }

        /** The way that most programs use such a helper. */
        Object suppliedWell(String key, Supplier<Object> source) {
            return cache.computeIfAbsent(key, k -> source.get());
        }

        Object all() {
            return suppliedWell("all", () -> client.load("all"));
        }

        Object allAgain() {
            return suppliedWell("all", () -> client.load("all"));
        }

        Object user(String id) {
            return suppliedWell(String.format("user:%s", id), () -> client.load(id));
        }

        Object render(Account account) {
            return suppliedWell("account:" + account.getId(), () -> client.load(account.getCurrency()));
        }

        /** Each of the two asks for another currency. */
        Object converted(String product, String currency) {
            return cache.computeIfAbsent(product, p -> client.load(p + currency)); // bad
        }

        Object euro(String product) {
            return converted(product, "EUR");
        }

        Object dollar(String product) {
            return converted(product, "USD");
        }

        /** An account has one currency. */
        Object ofAccount(String id, String currency) {
            return cache.computeIfAbsent(id, i -> client.load(i + currency));
        }

        Object account(Account account) {
            return ofAccount(account.getId(), account.getCurrency());
        }

        /** The kind says which text it is. */
        Object ofKind(Kind kind, String text) {
            return cache.computeIfAbsent(kind, k -> client.load(k + text));
        }

        Object kind(Kind kind) {
            return ofKind(kind, client.load(kind.name()));
        }

        /** The map belongs to the caller. */
        static Object through(Map<Object, Object> own, String product, String currency, Client client) {
            return own.computeIfAbsent(product, p -> client.load(product + currency));
        }

        /** Each caller hands over the same client. */
        Object with(String product, Client other) {
            return cache.computeIfAbsent(product, p -> other.load(product));
        }

        Object withOwn(String product) {
            return with(product, client);
        }

        /** What is the same every time. */
        Object fixed(String product, String suffix, Locale locale, long now) {
            return cache.computeIfAbsent(product, p -> client.load(p + suffix + locale + now));
        }

        Object withFixed(String product) {
            return fixed(product, ".json", client.locale(), System.currentTimeMillis());
        }

        /** Only one currency gets to the cache. */
        Object compared(String product, String currency) {
            if (!currency.equals("EUR")) {
                return client.load(product + currency);
            }
            return cache.computeIfAbsent(product, p -> client.load(p + currency));
        }

        record Counter(String name, String owner) {}

        /** No cache: whoever comes first owns the counter. */
        Object counter(String name, String owner) {
            return cache.computeIfAbsent(name, n -> new Counter(name, owner));
        }

        /** The mode comes from the first call and stays the same. */
        Object steps(int number, String mode) {
            return cache.computeIfAbsent(number, n -> client.load(mode + (number > 0 ? steps(number - 1, mode) : "")));
        }

        Object allSteps(int number) {
            return steps(number, "fast");
        }

        /** So many ways to put a text together that nobody can list them. */
        Object many(String id, Map<String, String> options) {
            String url = "https://example.com/" + id;
            if (options.get("a") != null) url += "&a=" + options.get("a");
            if (options.get("b") != null) url += "&b=" + options.get("b");
            if (options.get("c") != null) url += "&c=" + options.get("c");
            if (options.get("d") != null) url += "&d=" + options.get("d");
            if (options.get("e") != null) url += "&e=" + options.get("e");
            if (options.get("f") != null) url += "&f=" + options.get("f");
            if (options.get("g") != null) url += "&g=" + options.get("g");
            if (options.get("h") != null) url += "&h=" + options.get("h");
            if (options.get("i") != null) url += "&i=" + options.get("i");
            if (options.get("j") != null) url += "&j=" + options.get("j");
            return ofUrl(id, url);
        }

        private Object ofUrl(String id, String url) {
            return cache.computeIfAbsent(id, k -> client.load(url));
        }

        Object withDefault(String product, String currency) {
            var wanted = currency == null ? "EUR" : currency;
            return cache.computeIfAbsent(product, p -> client.load(p + wanted)); // bad
        }

        /** The price is made of more than the key, although it is a new object. */
        Object priced(String product, String currency) {
            return cache.computeIfAbsent(product, p -> new Pair(product, client.load(p + currency))); // bad
        }

        /** The number of the request is only in the message. */
        Object found(String id, String requestId) {
            return cache.computeIfAbsent(
                    id, k -> client.find(id).orElseThrow(() -> new IllegalStateException(requestId + ": no " + k)));
        }

        Object pool(String name, int size) {
            return cache.computeIfAbsent(name, n -> Executors.newFixedThreadPool(size));
        }

        Object room(String name, String owner) {
            return cache.computeIfAbsent(name, n -> List.of(n, owner));
        }

        private String header = "a";
        private String footer = "b";

        /** Two fields, each with a text of its own. */
        Object part(String text, String kind) {
            return cache.computeIfAbsent(text, t -> client.load(t + kind));
        }

        Object head() {
            return part(header, "header");
        }

        Object foot() {
            return part(footer, "footer");
        }

        private static final String EURO = "EUR";

        /** The same currency, once with a name. */
        Object inEuro(String product, String currency) {
            return cache.computeIfAbsent(product, p -> client.load(p + currency));
        }

        Object euroHere(String product) {
            return inEuro(product, "EUR");
        }

        Object euroThere(String product) {
            return inEuro(product, EURO);
        }

        /** Two methods that call each other and hand on what the first call said. */
        Object visit(int node, String mode) {
            return cache.computeIfAbsent(node, n -> client.load(mode + children(node, mode)));
        }

        private Object children(int node, String mode) {
            return node > 9 ? "" : visit(node + 1, mode);
        }

        Object visitAll(int node) {
            return visit(node, "fast");
        }

        interface Request {
            String product();
            Account payer();
        }

        record PartKey(String product, boolean isEmpty) {
            static PartKey of(Request request, String settings) {
                return new PartKey(request.product(), settings.isEmpty());
            }
        }

        /** Only a part of the settings gets into the key, and nothing of the account that they belong to. */
        Object partly(Request request, String settings, Account payer) {
            return cache.computeIfAbsent(PartKey.of(request, settings), k -> client.load(payer.getCurrency())); // bad
        }

        Object pay(Request request, Request other) {
            return partly(request, settingsOf(other.payer()), other.payer());
        }

        private String settingsOf(Account account) {
            return client.load(account.getId());
        }

        /** The settings of an account, under its number. */
        Object token(Account account, String settings) {
            return cache.computeIfAbsent(account.getId(), k -> client.load(settings));
        }

        Object request(Request request) {
            return token(request.payer(), settingsOf(request.payer()));
        }
    }

    /** A new one for each text, so that it does not matter that the key leaves out the text. */
    static class Solver {
        private final Map<Integer, String> known = new ConcurrentHashMap<>();

        String count(int at, String text) {
            return known.computeIfAbsent(at, a -> text.substring(at));
        }
    }

    static class Kept {
        private final Map<String, String> known = new ConcurrentHashMap<>();

        String load(String product, String currency) {
            return known.computeIfAbsent(product, p -> p.concat(currency)); // bad
        }
    }

    @Bean
    Kept kept() {
        return new Kept();
    }

    static String solve(String text) {
        return new Solver().count(0, text);
    }

    private static final Rates RATES = new Rates(n -> n);

    public static void main(String[] args) {
        System.out.println(RATES);
        var prices = new Prices();
        System.out.println(prices.price("a", "b") + prices.complete("a", "b") + prices.standard("a", "b")
                + prices.unused("a", "b"));
    }
}
