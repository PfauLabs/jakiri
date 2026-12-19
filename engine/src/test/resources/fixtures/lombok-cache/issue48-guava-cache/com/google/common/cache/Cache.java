package com.google.common.cache;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentMap;

public interface Cache<K, V> {
    V getIfPresent(Object key);

    V get(K key, Callable<? extends V> loader);

    Map<K, V> getAllPresent(Iterable<?> keys);

    void put(K key, V value);

    void putAll(Map<? extends K, ? extends V> m);

    void invalidate(Object key);

    void invalidateAll(Iterable<?> keys);

    void invalidateAll();

    long size();

    Object stats();

    ConcurrentMap<K, V> asMap();

    void cleanUp();
}
