package demo;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import org.springframework.web.client.RestTemplate;

public final class Main {
    static HttpRequest forever(String url) {
        return HttpRequest.newBuilder(URI.create(url)).GET().build(); // bad
    }

    static HttpRequest limited(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
    }

    /** The one who made the builder knows about the limit. */
    static HttpRequest given(HttpRequest.Builder builder) {
        return builder.header("a", "b").build();
    }

    static RestTemplate client() {
        return new RestTemplate(); // bad
    }

    static RestTemplate limitedClient(Object factory) {
        var client = new RestTemplate();
        client.setRequestFactory(factory);
        return client;
    }

    static InputStream open(String url) throws IOException {
        return URI.create(url).toURL().openStream(); // bad
    }

    static InputStream resource() throws IOException {
        return Main.class.getResource("a.txt").openStream();
    }

    static int connect(String url) throws IOException {
        var connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setReadTimeout(5000);
        return connection.getResponseCode();
    }

    public static void main(String[] args) throws IOException {
        System.out.println(forever("a") + "" + limited("a") + given(HttpRequest.newBuilder()) + client()
                + limitedClient("") + open("a") + resource() + connect("a"));
    }
}
