package demo;

import java.util.concurrent.*;
import org.springframework.security.core.context.SecurityContextHolder;

public final class Main {
    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<StringBuilder> BUFFER = ThreadLocal.withInitial(StringBuilder::new);
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    static String user() {
        return SecurityContextHolder.getContext().toString();
    }

    void audit(String text) {
        pool.submit(() -> System.out.println(text + user())); // bad
        var user = user();
        pool.submit(() -> System.out.println(text + user));
    }

    CompletableFuture<String> tenant() {
        TENANT.set("a");
        return CompletableFuture.supplyAsync(() -> "for " + TENANT.get()); // bad
    }

    CompletableFuture<String> carried() {
        var tenant = TENANT.get();
        return CompletableFuture.supplyAsync(() -> {
            TENANT.set(tenant);
            return "for " + TENANT.get() + BUFFER.get();
        });
    }

    CompletableFuture<Integer> buffer() {
        return CompletableFuture.supplyAsync(() -> BUFFER.get().length());
    }

    public static void main(String[] args) {
        var main = new Main();
        main.audit("a");
        System.out.println(main.tenant() + "" + main.carried() + main.buffer());
        main.pool.shutdown();
    }
}
