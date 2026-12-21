package demo;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public final class AllOfAnon {
    CompletableFuture<String> okAllOfJoinInAnonymousFunction(CompletableFuture<String> f1, CompletableFuture<String> f2) {
        return CompletableFuture.allOf(f1, f2).thenApply(new Function<Void, String>() {
            @Override
            public String apply(Void unused) {
                return f1.join() + f2.join();
            }
        });
    }

    CompletableFuture<String> badAnonymousJoinWithoutAllOf(CompletableFuture<String> f1) {
        return CompletableFuture.completedFuture((Void) null).thenApply(new Function<Void, String>() {
            @Override
            public String apply(Void unused) {
                return f1.join();
            }
        });
    }

    CompletableFuture<String> badNamedLocalClassInsideAllOfMethod(CompletableFuture<String> f1) {
        CompletableFuture.allOf(f1);
        class NamedHelper {
            CompletableFuture<String> runAsyncBad() {
                return CompletableFuture.supplyAsync(() -> f1.join());
            }
        }
        return new NamedHelper().runAsyncBad();
    }
}
