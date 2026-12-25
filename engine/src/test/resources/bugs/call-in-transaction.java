package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

public final class Main {
    @Service
    static class Orders {
        private final JdbcTemplate jdbc = new JdbcTemplate();
        private final Shop shop = new Shop();

        @Transactional
        public void pay(long id) {
            jdbc.update("update orders set state = 'PAYING' where id = ?", id);
            shop.charge(id); // bad
        }

        public void payOutside(long id) {
            shop.charge(id);
            finish(id);
        }

        @Transactional
        public void finish(long id) {
            jdbc.update("update orders set state = 'PAID' where id = ?", id);
        }
    }

    static class Shop {
        private final RestTemplate client = new RestTemplate();

        String charge(long id) {
            return client.getForObject("https://shop/charge/{id}", String.class, id);
        }
    }

    public static void main(String[] args) {
        new Orders().pay(1);
        new Orders().payOutside(1);
    }
}
