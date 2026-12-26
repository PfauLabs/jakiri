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

    record Actor(String login) {}

    /** The given one, or else the one of the request. */
    static String login(Actor actor) {
        if (actor == null) {
            return user();
        }
        return actor.login();
    }

    static void write(String text, Actor actor) {
        System.out.println(text + login(actor));
    }

    void actors(String name) {
        pool.submit(() -> write("a", new Actor(name)));
        pool.submit(() -> {
            var actor = new Actor(name);
            write("b", actor);
        });
        pool.submit(() -> write("c", null)); // bad
        pool.submit(() -> write("d", find(name))); // bad
    }

    static Actor find(String name) {
        return name.isEmpty() ? null : new Actor(name);
    }

    static String unless(Actor actor) {
        if (actor != null && !actor.login().isEmpty()) {
            return actor.login();
        }
        return user();
    }

    void empty(String name) {
        pool.submit(() -> System.out.println(unless(new Actor(name)))); // bad
    }

    static String again(Actor actor) {
        actor = find(actor.login());
        return actor == null ? user() : actor.login();
    }

    static String maybe(Actor given, boolean isTrusted) {
        Actor actor = null;
        if (isTrusted) {
            actor = given;
        }
        return actor == null ? user() : actor.login();
    }

    void others(String name) {
        pool.submit(() -> System.out.println(again(new Actor(name)))); // bad
        pool.submit(() -> System.out.println(maybe(new Actor(name), name.isEmpty()))); // bad
    }

    public static void main(String[] args) {
        var main = new Main();
        main.audit("a");
        System.out.println(main.tenant() + "" + main.carried() + main.buffer());
        main.pool.shutdown();
    }
}
