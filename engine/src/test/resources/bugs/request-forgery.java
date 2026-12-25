package demo;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Set;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

@RestController
public final class Main {
    private static final Set<String> HOSTS = Set.of("example.com");
    private final RestTemplate client = new RestTemplate();

    @GetMapping("/fetch")
    public String fetch(@RequestParam String url) {
        return client.getForObject(url, String.class); // bad
    }

    @GetMapping("/fetch-http")
    public String fetchHttp(@RequestParam String url) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build(); // bad
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    /** The server is fixed. */
    @GetMapping("/page")
    public String page(@RequestParam String page) {
        return client.getForObject("https://example.com/" + page, String.class);
    }

    @GetMapping("/checked")
    public String checked(@RequestParam String url) {
        if (!HOSTS.contains(URI.create(url).getHost())) {
            throw new IllegalArgumentException(url);
        }
        return client.getForObject(URI.create(url).getPath(), String.class);
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
