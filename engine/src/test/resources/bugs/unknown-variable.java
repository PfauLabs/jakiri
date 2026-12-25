package demo;

import java.util.*;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class Main {
    private static final String NAME = "short";
    static final String PREFIX = "/users/{userId}";

    @Cacheable(value = "users", key = "#userId")
    public String user(Long id) { // bad
        return "user " + id;
    }

    @Cacheable(value = "names", key = "#id + '#other' + #p0 + #root.methodName")
    public String name(Long id) {
        return "name " + id;
    }

    @PreAuthorize("#account == authentication.name")
    @GetMapping("/a/{owner}")
    public String account(@PathVariable String owner) { // bad
        return owner;
    }

    @GetMapping("/b/{noteid}")
    public String note(@PathVariable Long noteId) { // bad
        return "note " + noteId;
    }

    @GetMapping({"/c/{id:[0-9]+}/{*rest}", "/d/{id}"})
    public String all(@PathVariable Long id, @PathVariable("rest") Optional<String> rest) {
        return id + rest.orElse("");
    }

    @GetMapping("/e/{short}")
    public String constant(@PathVariable(NAME) String name, @PathVariable(value = "more", required = false) String more) {
        return name + more;
    }

    @Cacheable(value = "times#60s", key = "#id")
    @PreAuthorize("#oauth2.hasScope('read')")
    @GetMapping("/g/{user-id}/{name:[a-z-]+}-{version:\\d\\.\\d}{ext:\\.[a-z]{2,3}}")
    public String odd(
            @PathVariable("user-id") Long id,
            @PathVariable String name,
            @PathVariable String version,
            @PathVariable String ext) {
        return id + name + version + ext;
    }

    @GetMapping(PREFIX + "/orders")
    public String prefixed(@PathVariable Long userId) {
        return "orders " + userId;
    }

    @GetMapping("/f/{a}")
    public String map(@PathVariable Map<String, String> values) {
        return values.toString();
    }

    public static void main(String[] args) {
        System.out.println(new Main().user(1L) + new Main().name(1L));
    }
}

@RestController
@RequestMapping(Main.PREFIX)
class Orders {
    @GetMapping("/orders")
    public String all(@PathVariable Long userId) {
        return "orders " + userId;
    }
}
