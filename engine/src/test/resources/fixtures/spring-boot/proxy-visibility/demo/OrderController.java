package demo;

import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderController {
    private final OrderService orders;
    private final InheritedTxService inherited;
    private final PlainService plain;

    public OrderController(OrderService orders, InheritedTxService inherited, PlainService plain) {
        this.orders = orders;
        this.inherited = inherited;
        this.plain = plain;
    }

    public String run() {
        return orders.createOrder() + inherited.save() + plain.cachedLookup() + plain.samePkgOnly();
    }
}
