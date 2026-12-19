package com.github.benmanes.caffeine.cache;

import java.util.concurrent.CompletableFuture;

public interface AsyncCache<K, V> {
    CompletableFuture<V> getIfPresent(K key);

    void put(K key, CompletableFuture<V> valueFuture);

    Cache<K, V> synchronous();
}
