package demo;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    static class Order {
        @NotNull
        private String product;

        public String getProduct() {
            return product;
        }
    }

    record Free(String text) {}

    @PostMapping("/unchecked")
    public String unchecked(@RequestBody Order order) { // bad
        return order.getProduct();
    }

    @PostMapping("/checked")
    public String checked(@Valid @RequestBody Order order) {
        return order.getProduct();
    }

    @PostMapping("/free")
    public String free(@RequestBody Free free) {
        return free.text();
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
