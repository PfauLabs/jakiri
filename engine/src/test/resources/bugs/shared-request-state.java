package demo;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@RestController
public class Main {
    private String user = "";
    private String motto = "";
    private String locked = "";
    private final Reports reports;

    Main(Reports reports) {
        this.reports = reports;
    }

    @GetMapping("/hello")
    public String hello(@RequestParam String name) {
        user = name; // bad
        return greeting();
    }

    private String greeting() {
        return "Hello " + user;
    }

    /** Everyone is meant to see it. */
    @PostMapping("/motto")
    public void setMotto(@RequestParam String text) {
        motto = text;
        System.out.println("now " + motto);
    }

    @GetMapping("/motto")
    public String motto() {
        return motto;
    }

    @GetMapping("/locked")
    public String locked(@RequestParam String name) {
        synchronized (this) {
            locked = name;
            return locked;
        }
    }

    @GetMapping("/report")
    public String report(@RequestParam long id) {
        return reports.make(id);
    }

    @Service
    static class Reports {
        private List<String> lines = List.of();

        String make(long id) {
            lines = load(id); // bad
            return String.join(",", lines);
        }

        private static List<String> load(long id) {
            return List.of("" + id);
        }
    }

    public static void main(String[] args) {
        System.out.println(new Main(new Reports()).hello("a"));
    }
}
