package demo;

import org.springframework.stereotype.Service;

@Service
public class OrderService {
    private final String name;

    public OrderService(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }
}
