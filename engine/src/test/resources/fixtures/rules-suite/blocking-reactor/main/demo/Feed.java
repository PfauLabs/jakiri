package demo;

import java.nio.file.Files;
import java.nio.file.Path;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

public class Feed {
    Mono<String> bad(Path p) {
        return Mono.fromCallable(() -> Files.readString(p));
    }

    Mono<String> good(Path p) {
        return Mono.fromCallable(() -> Files.readString(p))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public static void main(String[] args) {
        var f = new Feed();
        f.bad(Path.of("a"));
        f.good(Path.of("b"));
    }
}
