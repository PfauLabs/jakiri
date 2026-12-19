package demo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class OrderService {
    private final String unusedInjected;
    private final Map<String, Integer> refCounts = new ConcurrentHashMap<>();

    public OrderService(String unusedInjected) {
        this.unusedInjected = unusedInjected;
    }

    public void touch(String k) {
        refCounts.compute(k, (key, prev) -> prev == null ? 1 : prev + 1);
    }
}
