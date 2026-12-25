package demo;

import java.util.*;
import java.util.concurrent.*;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private final Map<String, Integer> visits = new ConcurrentHashMap<>();
    private final Map<String, Integer> recent = new ConcurrentHashMap<>();
    private final Map<Integer, String> byCode = new ConcurrentHashMap<>();
    private final List<String> history = Collections.synchronizedList(new ArrayList<>());

    @GetMapping("/visit")
    public int visit(@RequestParam String name) {
        history.add(name.trim()); // bad
        return visits.merge(name, 1, Integer::sum); // bad
    }

    @GetMapping("/recent")
    public void recent(@RequestParam String name) {
        if (recent.size() > 100) {
            recent.clear();
        }
        recent.put(name, 1);
    }

    /** There are only so many codes. */
    @GetMapping("/code")
    public void code(@RequestParam int code) {
        byCode.put(code % 10, "x");
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
