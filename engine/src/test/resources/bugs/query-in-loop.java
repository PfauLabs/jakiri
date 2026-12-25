package demo;

import jakarta.persistence.*;
import java.util.*;
import java.util.stream.*;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    record User(long id, String name, long team) {}

    interface Users extends CrudRepository<User, Long> {
        User findByName(String name);
    }

    @Entity
    static class Order {
        @OneToMany
        private List<String> items = new ArrayList<>();

        @ManyToOne(fetch = FetchType.LAZY)
        private Customer customer = new Customer();

        List<String> getItems() { return items; }

        Customer getCustomer() { return customer; }
    }

    @Entity
    static class Customer {
        private String name = "";
        private long id;

        String getName() { return name; }

        long getId() { return id; }
    }

    interface Orders extends CrudRepository<Order, Long> {
        @Query("select o from Order o join fetch o.items")
        List<Order> withItems();
    }

    @Service
    static class OrderService {
        private final Orders orders;

        OrderService(Orders orders) {
            this.orders = orders;
        }

        int count() {
            var count = 0;
            for (var order : orders.findAll()) {
                count += order.getItems().size(); // bad
            }
            return count;
        }

        List<String> names() {
            return orders.findAll().stream().map(this::nameOf).toList();
        }

        private String nameOf(Order order) {
            return order.getCustomer().getName(); // bad
        }

        int fetched() {
            var count = 0;
            for (var order : orders.withItems()) {
                count += order.getItems().size();
            }
            return count;
        }

        int given() {
            List<Order> all = null;
            all = orders.findAll();
            return itemsOf(all);
        }

        private static int itemsOf(List<Order> all) {
            var count = 0;
            for (var order : all) {
                count += order.getItems().size(); // bad
            }
            return count;
        }

        List<Order> all() {
            return orders.findAll();
        }

        int givenFetched() {
            return fetchedItemsOf(orders.withItems());
        }

        /** Replaces what it was given. */
        int replaced(List<Order> all) {
            all = orders.withItems();
            var count = 0;
            for (var order : all) {
                count += order.getItems().size();
            }
            return count;
        }

        private static int fetchedItemsOf(List<Order> all) {
            var count = 0;
            for (var order : all) {
                count += order.getItems().size();
            }
            return count;
        }

        /** The proxy knows the id. */
        List<Long> ids() {
            return orders.findAll().stream().map(o -> o.getCustomer().getId()).toList();
        }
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

    @GetMapping("/orders")
    public String orders() {
        var orders = new OrderService(null);
        return orders.count() + "" + orders.names() + orders.fetched() + orders.ids() + orders.given() + orders.givenFetched() + orders.replaced(orders.all());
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
