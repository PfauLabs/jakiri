package demo;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    @GetMapping("/login")
    public void login(@RequestParam String next, HttpServletResponse response) throws IOException {
        response.sendRedirect(next); // bad
    }

    @GetMapping("/back")
    public String back(@RequestParam String to) {
        return "redirect:" + to; // bad
    }

    @GetMapping("/here")
    public String here(@RequestParam String page) {
        return "redirect:/pages/" + page;
    }

    @GetMapping("/item")
    public void item(@RequestParam String id, HttpServletResponse response) throws IOException {
        var url = "https://example.com";
        if (!id.isEmpty()) {
            url = url + "/items/" + id;
        }
        response.sendRedirect(url);
    }

    @GetMapping("/local")
    public void local(@RequestParam String next, HttpServletResponse response) throws IOException {
        if (next.startsWith("/")) {
            response.sendRedirect(next);
        }
    }

    @GetMapping("/web")
    public void web(@RequestParam String next, HttpServletResponse response) throws IOException {
        if (next.startsWith("http")) {
            response.sendRedirect(next); // bad
        }
    }

    @GetMapping("/known")
    public void known(@RequestParam String next, HttpServletResponse response) throws IOException {
        if ("example.com".equals(URI.create(next).getHost())) {
            response.sendRedirect(next);
        }
    }
}
