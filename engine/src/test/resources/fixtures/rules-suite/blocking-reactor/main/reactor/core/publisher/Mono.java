package reactor.core.publisher;

import java.util.concurrent.Callable;
import reactor.core.scheduler.Scheduler;

public final class Mono<T> {
    public static <T> Mono<T> fromCallable(Callable<T> c) {
        return new Mono<>();
    }

    public Mono<T> subscribeOn(Scheduler s) {
        return this;
    }
}
