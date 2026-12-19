package com.github.benmanes.caffeine.cache;

public final class Caffeine<K, V> {
    public static Caffeine<Object, Object> newBuilder() {
        return new Caffeine<>();
    }

    public <K1 extends K, V1 extends V> Cache<K1, V1> build() {
        return null;
    }

    public <K1 extends K, V1 extends V> AsyncCache<K1, V1> buildAsync() {
        return null;
    }
}
