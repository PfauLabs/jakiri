package demo;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.LoadingCache;
import java.util.List;
import java.util.Map;

final class Registry {
    private static final Cache<String, List<String>> WRITE_ONLY_PUT =
            CacheBuilder.newBuilder().build();
    private static final Cache<String, List<String>> WRITE_ONLY_MULTI =
            CacheBuilder.newBuilder().build();
    private static final Cache<String, List<String>> READ_VIA_GET_IF_PRESENT =
            CacheBuilder.newBuilder().build();
    private static final Cache<String, List<String>> READ_VIA_AS_MAP =
            CacheBuilder.newBuilder().build();
    private static final LoadingCache<String, List<String>> READ_VIA_GET_UNCHECKED =
            CacheBuilder.newBuilder().buildLoading();

    static void record(String key, List<String> groups) {
        WRITE_ONLY_PUT.put(key, groups);
        WRITE_ONLY_MULTI.putAll(Map.of(key, groups));
        WRITE_ONLY_MULTI.invalidate(key);
        WRITE_ONLY_MULTI.invalidateAll();
        WRITE_ONLY_MULTI.cleanUp();
        READ_VIA_GET_IF_PRESENT.put(key, groups);
        READ_VIA_AS_MAP.put(key, groups);
        READ_VIA_GET_UNCHECKED.put(key, groups);
    }

    static List<String> lookup(String key) {
        var a = READ_VIA_GET_IF_PRESENT.getIfPresent(key);
        var b = READ_VIA_AS_MAP.asMap().get(key);
        var c = READ_VIA_GET_UNCHECKED.getUnchecked(key);
        return a != null ? a : (b != null ? b : c);
    }
}
