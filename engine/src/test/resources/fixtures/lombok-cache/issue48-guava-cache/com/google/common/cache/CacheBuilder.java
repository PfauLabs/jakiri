package com.google.common.cache;

public final class CacheBuilder<K, V> {
    public static CacheBuilder<Object, Object> newBuilder() {
        return new CacheBuilder<>();
    }

    public <K1 extends K, V1 extends V> Cache<K1, V1> build() {
        return null;
    }

    public <K1 extends K, V1 extends V> LoadingCache<K1, V1> buildLoading() {
        return null;
    }
}
