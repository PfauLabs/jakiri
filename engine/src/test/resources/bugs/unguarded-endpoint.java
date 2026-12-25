package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private final JdbcTemplate jdbc = new JdbcTemplate();

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/add")
    public int add(@RequestParam String name) {
        return jdbc.update("insert into users values (?)", name);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/rename")
    public int rename(@RequestParam String name) {
        return jdbc.update("update users set name = ?", name);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/count")
    public Integer count() {
        return jdbc.queryForObject("select count(*) from users", Integer.class);
    }

    @DeleteMapping("/{id}")
    public int remove(@PathVariable long id) { // bad
        return jdbc.update("delete from users where id = ?", id);
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
