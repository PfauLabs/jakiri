package demo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private static final String NOBODY = String.valueOf(0);
    private static final ThreadLocal<String> USER = new ThreadLocal<>();
    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, String>> CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<String> PREVIOUS = new ThreadLocal<>();
    private static final ThreadLocal<List<String>> BUFFER = new ThreadLocal<>();
    private static final ThreadLocal<SimpleDateFormat> DAY = new ThreadLocal<>();
    private static final ThreadLocal<SimpleDateFormat> FORMAT = new ThreadLocal<>();

    @GetMapping("/a")
    public String a(@RequestParam String user, @RequestParam String tenant) {
        USER.set(user); // bad
        TENANT.set(tenant);
        BUSY.set(true);
        try {
            return format() + USER.get() + TENANT.get() + BUSY.get();
        } finally {
            BUSY.set(false);
            TENANT.remove();
        }
    }

    @GetMapping("/b")
    public String b(@RequestParam String name) {
        put("name", name);
        return CONTEXT.get().toString() + PREVIOUS.get();
    }

    private static void put(String key, String value) {
        var map = CONTEXT.get();
        if (map == null) {
            map = new HashMap<>();
        }
        map.put(key, value);
        CONTEXT.set(map); // bad
    }

    @GetMapping("/c")
    public String c(@RequestParam String name) {
        var previous = PREVIOUS.get();
        PREVIOUS.set(name);
        try {
            return PREVIOUS.get();
        } finally {
            PREVIOUS.set(previous == null ? NOBODY : previous);
        }
    }

    @GetMapping("/d")
    public String d(@RequestParam String name) {
        BUFFER.get().add(name);
        try {
            return day(new Date()) + BUFFER.get();
        } finally {
            BUFFER.get().clear();
        }
    }

    private static void fill(String name) {
        var buffer = BUFFER.get();
        if (buffer == null) {
            buffer = new ArrayList<>();
        }
        buffer.add(name);
        BUFFER.set(buffer);
    }

    private static String day(Date date) {
        fill("day");
        var format = DAY.get();
        if (format == null) {
            format = new SimpleDateFormat("dd");
            DAY.set(format);
        }
        return format.format(date);
    }

    /** One for each thread, on purpose. */
    private static String format() {
        var format = FORMAT.get();
        if (format == null) {
            format = new SimpleDateFormat("yyyy");
            FORMAT.set(format);
        }
        return format.format(new Date());
    }
}
