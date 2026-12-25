package demo;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

@RestController
public class Main {
    private final RestTemplate client = new RestTemplate();
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();
    private String rate = "";

    @GetMapping("/rate")
    public synchronized String rate() {
        if (rate.isEmpty()) {
            rate = load(); // bad
        }
        return rate;
    }

    private String load() {
        return client.getForObject("https://example.com/rate", String.class);
    }

    @GetMapping("/slow")
    public String slow() throws InterruptedException {
        lock.lock();
        try {
            Thread.sleep(500); // bad
            return rate;
        } finally {
            lock.unlock();
        }
    }

    @GetMapping("/before")
    public String before() {
        var loaded = load();
        synchronized (this) {
            rate = loaded;
            return rate;
        }
    }

    @GetMapping("/each")
    public String each(@RequestParam String user) {
        synchronized (locks.computeIfAbsent(user, k -> new Object())) {
            return client.getForObject("https://example.com/users/{user}", String.class, user);
        }
    }

    private final Object reloading = new Object();

    /** Nobody but the next reload waits for it. */
    @PostMapping("/reload")
    public void reload() {
        synchronized (reloading) {
            rate = load();
        }
    }
}
