package demo;

import java.util.*;
import java.util.stream.*;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    record User(long id, String name, long team) {}

    interface Users extends CrudRepository<User, Long> {
        User findByName(String name);
    }

    @Service
    static class UserService {
        private final Users users;

        UserService(Users users) {
            this.users = users;
        }

        String nameOf(long id) {
            return users.findById(id).map(User::name).orElse("?");
        }
    }

    private final Users users;
    private final UserService service;

    Main(Users users, UserService service) {
        this.users = users;
        this.service = service;
    }

    @PostMapping("/loop")
    public List<String> loop(@RequestBody List<Long> ids) {
        var names = new ArrayList<String>();
        for (var id : ids) {
            names.add(service.nameOf(id)); // bad
        }
        return names;
    }

    @PostMapping("/stream")
    public List<User> stream(@RequestBody List<String> names) {
        return names.stream().map(n -> users.findByName(n)).toList(); // bad
    }

    /** One query for all. */
    @PostMapping("/together")
    public List<String> together(@RequestBody List<Long> ids) {
        var names = new ArrayList<String>();
        for (var user : users.findAllById(ids)) {
            names.add(user.name());
        }
        return names;
    }

    /** Each change is a statement of its own anyway. */
    @PostMapping("/save")
    public void save(@RequestBody List<User> all) {
        all.forEach(u -> users.save(u));
    }

    /** Never more than two. */
    @GetMapping("/few")
    public List<User> few() {
        return Stream.concat(List.of("a", "b").stream().map(n -> users.findByName(n)), Stream.of()).toList();
    }

    /** Runs once, not for a request. */
    static void report(Users users, List<Long> ids) {
        for (var id : ids) {
            System.out.println(users.findById(id));
        }
    }

    public static void main(String[] args) {
        System.out.println(new Main(null, null));
        report(null, List.of());
    }
}
