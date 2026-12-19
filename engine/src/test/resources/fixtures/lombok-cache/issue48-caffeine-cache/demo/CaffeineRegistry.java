package demo;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.concurrent.CompletableFuture;

final class CaffeineRegistry {
    private static final Cache<String, String> DEAD_CACHE = Caffeine.newBuilder().build();
    private static final AsyncCache<String, String> DEAD_ASYNC = Caffeine.newBuilder().buildAsync();
    private static final Cache<String, String> READ_POLICY = Caffeine.newBuilder().build();
    private static final AsyncCache<String, String> READ_SYNC = Caffeine.newBuilder().buildAsync();

    static void run(String k, String v) {
        DEAD_CACHE.put(k, v);
        DEAD_CACHE.invalidate(k);
        DEAD_CACHE.cleanUp();
        DEAD_ASYNC.put(k, CompletableFuture.completedFuture(v));
        READ_POLICY.put(k, v);
        READ_SYNC.put(k, CompletableFuture.completedFuture(v));
        System.out.println(READ_POLICY.policy());
        System.out.println(READ_SYNC.synchronous());
    }
}
