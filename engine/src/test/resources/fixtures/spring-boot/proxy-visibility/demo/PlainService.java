package demo;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

@Service
public class PlainService {
    @Cacheable("items")
    public String cachedLookup() {
        return internalHelper();
    }

    public String internalHelper() {
        return "x";
    }

    public String samePkgOnly() {
        return "y";
    }
}
