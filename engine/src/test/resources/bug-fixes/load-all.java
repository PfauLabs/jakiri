package demo;

import java.util.List;
import org.springframework.data.repository.CrudRepository;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    record User(long id, String name) {}

    interface Users extends CrudRepository<User, Long> {}

    private final Users users;

    Main(Users users) {
        this.users = users;
    }

    @GetMapping("/find")
    public List<User> find(@RequestParam String name) {
        return users.findAll().stream().filter(u -> u.name().equals(name)).toList();
    }

    @GetMapping("/size")
    public int size() {
        return users.findAll().size();
    }

    @GetMapping("/all")
    public List<String> all() {
        return users.findAll().stream().map(User::name).toList();
    }

    @GetMapping("/count")
    public long count() {
        return users.count();
    }

    public static void main(String[] args) {
        System.out.println(new Main(null));
    }
}
// fixed:
package demo;

import java.util.List;
import org.springframework.data.repository.CrudRepository;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    record User(long id, String name) {}

    interface Users extends CrudRepository<User, Long> {}

    private final Users users;

    Main(Users users) {
        this.users = users;
    }

    @GetMapping("/find")
    public List<User> find(@RequestParam String name) {
        return users.findAll().stream().filter(u -> u.name().equals(name)).toList();
    }

    @GetMapping("/size")
    public int size() {
        return (int) users.count();
    }

    @GetMapping("/all")
    public List<String> all() {
        return users.findAll().stream().map(User::name).toList();
    }

    @GetMapping("/count")
    public long count() {
        return users.count();
    }

    public static void main(String[] args) {
        System.out.println(new Main(null));
    }
}
