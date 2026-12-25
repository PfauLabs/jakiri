package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
public class Main {
    private final JdbcTemplate jdbc;

    Main(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/name")
    public Mono<String> name(@RequestParam long id) {
        return Mono.just(id).map(this::load);
    }

    private String load(long id) {
        return jdbc.queryForObject("select name from users where id = ?", String.class, id); // bad
    }

    @GetMapping("/wait")
    public Mono<String> slow(@RequestParam String text) {
        return Mono.just(text).map(t -> {
            pause();
            return t;
        });
    }

    private static void pause() {
        try {
            Thread.sleep(100); // bad
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @GetMapping("/elsewhere")
    public Mono<String> elsewhere(@RequestParam long id) {
        return Mono.fromCallable(() -> read(id)).subscribeOn("elastic");
    }

    private String read(long id) {
        return jdbc.queryForObject("select text from notes where id = ?", String.class, id);
    }

    @GetMapping("/plain")
    public String plain(@RequestParam long id) {
        return read(id);
    }
}
