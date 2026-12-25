package demo;

import jakarta.persistence.*;
import java.util.*;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.CrudRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Main {
    @Entity
    static class Customer {
        private Long id = 1L;
        private String name = "";

        Long getId() { return id; }
        String getName() { return name; }
    }

    @Entity
    static class Order {
        @OneToMany
        private List<String> lines = new ArrayList<>();

        @ManyToOne(fetch = FetchType.LAZY)
        private Customer customer = new Customer();

        @OneToMany(fetch = FetchType.EAGER)
        private List<String> notes = new ArrayList<>();

        List<String> getLines() { return lines; }
        Customer getCustomer() { return customer; }
        List<String> getNotes() { return notes; }
    }

    interface Orders extends CrudRepository<Order, Long> {
        @EntityGraph(attributePaths = "lines")
        List<Order> findByOpenTrue();
    }

    private final Orders orders;

    Main(Orders orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelay = 1000)
    public void remind() {
        for (var order : orders.findAll()) {
            System.out.println(order.getLines().size()); // bad
            System.out.println(order.getCustomer().getId());
            System.out.println(order.getNotes().size());
        }
        bill();
    }

    private void bill() {
        var order = orders.findById(1L).orElseThrow();
        System.out.println(order.getCustomer().getName()); // bad
    }

    @Scheduled(fixedDelay = 1000)
    public void loaded() {
        orders.findByOpenTrue().forEach(System.out::println);
        for (var order : orders.findByOpenTrue()) {
            System.out.println(order.getLines().size());
        }
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void inTransaction() {
        for (var order : orders.findAll()) {
            System.out.println(order.getLines().size());
        }
    }

    @Service
    static class OrderService {
        private final Orders orders;

        OrderService(Orders orders) {
            this.orders = orders;
        }

        @Transactional
        public Order load(long id) {
            return orders.findById(id).orElseThrow();
        }

        @Transactional
        public Order loadAll(long id) {
            var order = orders.findById(id).orElseThrow();
            System.out.println(order.getLines().size());
            return order;
        }
    }

    private final OrderService service = new OrderService(null);

    /** The transaction is over when the service returns. */
    @Scheduled(fixedDelay = 1000)
    public void throughTheService() {
        System.out.println(service.load(1).getLines().size()); // bad
        System.out.println(service.loadAll(1).getLines().size());
    }
}
