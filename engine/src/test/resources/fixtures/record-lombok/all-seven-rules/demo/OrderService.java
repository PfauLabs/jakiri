package demo;

import java.util.logging.Logger;

public class OrderService {
    private static final Logger log = Logger.getLogger(OrderService.class.getName());
    private final String prefix;

    public OrderService(String prefix) {
        this.prefix = prefix;
    }

    public void run() {
        log.info(prefix);
    }
}
