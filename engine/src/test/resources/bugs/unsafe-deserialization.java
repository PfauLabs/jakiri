package demo;

import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.util.Base64;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    @PostMapping("/body")
    public String body(HttpServletRequest request) throws Exception {
        try (var in = new ObjectInputStream(request.getInputStream())) { // bad
            return in.readObject().toString();
        }
    }

    @PostMapping("/text")
    public String text(@RequestParam String state) throws Exception {
        var bytes = Base64.getDecoder().decode(state);
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes))) { // bad
            return in.readObject().toString();
        }
    }

    @PostMapping("/filtered")
    public String filtered(HttpServletRequest request) throws Exception {
        try (var in = new ObjectInputStream(request.getInputStream())) {
            in.setObjectInputFilter(ObjectInputFilter.Config.createFilter("java.lang.*;!*"));
            return in.readObject().toString();
        }
    }

    @GetMapping("/own")
    public String own() throws Exception {
        try (var in = new ObjectInputStream(new FileInputStream("cache.bin"))) {
            return in.readObject().toString();
        }
    }
}
