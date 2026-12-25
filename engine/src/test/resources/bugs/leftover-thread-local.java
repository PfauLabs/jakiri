package demo;

import java.text.SimpleDateFormat;
import java.util.Date;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private static final ThreadLocal<String> USER = new ThreadLocal<>();
    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();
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
