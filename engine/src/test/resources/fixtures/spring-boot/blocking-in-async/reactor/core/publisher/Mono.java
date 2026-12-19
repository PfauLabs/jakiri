package reactor.core.publisher;

import java.util.function.Supplier;

public class Mono<T> {
    public static <T> Mono<T> fromSupplier(Supplier<? extends T> s) {
        return new Mono<>();
    }

    public Mono<T> subscribeOn(Object scheduler) {
        return this;
    }
}
