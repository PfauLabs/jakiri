package demo;

import jakarta.persistence.*;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;

public final class Main {
    @Entity
    static class Customer {
        String name = "";
    }

    @Entity
    static class Order {
        @ManyToOne
        Customer customer = new Customer();

        @OneToMany
        List<Item> items = new ArrayList<>();
    }

    @Entity
    static class Item {}

    interface Orders extends JpaRepository<Order, Long> {
        @Query("select o from Order o left join fetch o.items where o.customer.name = :name")
        Page<Order> byName(String name, Pageable page); // bad

        @EntityGraph(attributePaths = "items")
        List<Order> findByCustomer(Customer customer, Pageable page); // bad

        @Query("select o from Order o join fetch o.customer c where c.name = :name")
        Page<Order> withCustomer(String name, Pageable page);

        @EntityGraph(attributePaths = "customer")
        Page<Order> findByItems(Item item, Pageable page);

        @Query("select o from Order o left join fetch o.items")
        List<Order> everything();
    }

    static void run(Orders orders, Pageable page) {
        System.out.println(orders.byName("a", page) + " " + orders.findByCustomer(new Customer(), page)
                + orders.withCustomer("a", page) + orders.findByItems(new Item(), page) + orders.everything());
    }

    public static void main(String[] args) {
        run(null, null);
    }
}
