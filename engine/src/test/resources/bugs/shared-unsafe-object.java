package demo;

import java.security.*;
import java.text.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private static final SimpleDateFormat FORMAT = new SimpleDateFormat("yyyy-MM-dd");
    private static final ThreadLocal<SimpleDateFormat> OWN =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd"));
    private final Map<String, String> sessions = new HashMap<>();
    private final Map<String, String> safe = new ConcurrentHashMap<>();
    private final MessageDigest digest;
    private final MessageDigest guarded;

    Main() throws NoSuchAlgorithmException {
        digest = MessageDigest.getInstance("SHA-256");
        guarded = MessageDigest.getInstance("SHA-256");
    }

    @GetMapping("/today")
    public String today() {
        return FORMAT.format(new Date()) + OWN.get().format(new Date()); // bad
    }

    @PostMapping("/login")
    public byte[] login(@RequestParam String name) throws CloneNotSupportedException {
        sessions.put(name, "x"); // bad
        safe.put(name, "x");
        var own = (MessageDigest) digest.clone();
        own.update(name.getBytes());
        return digest.digest(name.getBytes()); // bad
    }

    @PostMapping("/guarded")
    public synchronized byte[] guarded(@RequestParam String name) {
        return guarded.digest(name.getBytes());
    }

    public static void main(String[] args) throws NoSuchAlgorithmException {
        System.out.println(new Main());
    }
}
