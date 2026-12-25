package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

@Service
public class Main {
    private final RestTemplate client = new RestTemplate();
    private final JdbcTemplate jdbc = new JdbcTemplate();

    @Scheduled(fixedDelay = 1000)
    public void send() {
        jdbc.update("delete from mail where sent");
    }

    @Scheduled(fixedDelay = 60000)
    public void loadRates() {
        load("https://example.com/rates"); // bad
    }

    @Async
    @Scheduled(fixedDelay = 60000)
    public void loadNews() {
        load("https://example.com/news");
    }

    private void load(String url) {
        System.out.println(client.getForObject(url, String.class));
    }
}
