package com.github.benmanes.caffeine.cache;

import java.util.Map;

public interface Cache<K, V> {
    V getIfPresent(K key);

    void put(K key, V value);

    void putAll(Map<? extends K, ? extends V> map);

    void invalidate(K key);

    void invalidateAll();

    void cleanUp();

    Object policy();
}
