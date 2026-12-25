package demo;

import java.io.IOException;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    @GetMapping("/exec")
    public void exec(@RequestParam String host) throws IOException {
        Runtime.getRuntime().exec("ping " + host); // bad
    }

    @GetMapping("/shell")
    public void shell(@RequestParam String host) throws IOException {
        run(List.of("sh", "-c", "ping " + host));
    }

    private static void run(List<String> command) throws IOException {
        new ProcessBuilder(command).start();
    }

    @GetMapping("/shell-here")
    public void shellHere(@RequestParam String host) throws IOException {
        new ProcessBuilder("sh", "-c", "ping " + host).start(); // bad
    }

    /** One argument of a fixed program. */
    @GetMapping("/argument")
    public void argument(@RequestParam String host) throws IOException {
        new ProcessBuilder("ping", host).start();
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
