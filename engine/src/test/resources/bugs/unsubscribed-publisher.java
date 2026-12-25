package demo;

import reactor.core.publisher.Mono;

public final class Main {
    interface Store {
        Mono<String> save(String text);
    }

    static Mono<String> lost(Store store) {
        store.save("log"); // bad
        return store.save("a");
    }

    static Mono<String> together(Store store) {
        return store.save("a").then(store.save("log"));
    }

    static void started(Store store) {
        store.save("a").map(String::length).subscribe();
    }

    public static void main(String[] args) {
        Store store = text -> null;
        System.out.println(lost(store) + "" + together(store));
        started(store);
    }
}
