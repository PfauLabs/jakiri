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

    static InputStream resources() throws IOException {
        var urls = Main.class.getClassLoader().getResources("a.txt");
        InputStream last = null;
        while (urls.hasMoreElements()) {
            last = urls.nextElement().openConnection().getInputStream();
        }
        return last;
    }

    record Origin(URL url) {}

    static Origin origin() {
        return new Origin(Main.class.getResource("a.txt"));
    }

    static InputStream load(Origin origin) throws IOException {
        return origin.url().openConnection().getInputStream();
    }

    /** One of the two is a file, and only this one is read safely. */
    record Endpoint(URL home, URL logo) {}

    static Endpoint endpoint(String url) throws IOException {
        return new Endpoint(URI.create(url).toURL(), Main.class.getResource("logo.png"));
    }

    static InputStream home(Endpoint endpoint) throws IOException {
        return endpoint.home().openStream(); // bad
    }

    static InputStream logo(Endpoint endpoint) throws IOException {
        return endpoint.logo().openStream();
    }

    record Source(URL url) {}

    static InputStream either(String url) throws IOException {
        var source = url.isEmpty() ? new Source(Main.class.getResource("a.txt")) : new Source(URI.create(url).toURL());
        return source.url().openStream(); // bad
    }

    record Given(URL url) {}

    static Given given(URL url) {
        return new Given(url);
    }

    static Given found(URL url) {
        return given(url);
    }

    static InputStream loadGiven(Given given) throws IOException {
        return given.url().openStream();
    }

    /** One of the calls gives an address of someone else. */
    record Mixed(URL url) {}

    static Mixed mixed(URL url) {
        return new Mixed(url);
    }

    static InputStream loadMixed(Mixed mixed) throws IOException {
        return mixed.url().openStream(); // bad
    }

    record Even(URL url) {}

    record Odd(URL url) {}

    /** The two call each other, and one of them gets an address of someone else. */
    static void even(URL url, int n) throws IOException {
        loadEven(new Even(url));
        if (n > 0) {
            odd(url, n - 1);
        }
    }

    static void odd(URL url, int n) throws IOException {
        loadOdd(new Odd(url));
        if (n > 0) {
            even(url, n - 1);
        }
    }

    static InputStream loadEven(Even even) throws IOException {
        return even.url().openStream(); // bad
    }

    static InputStream loadOdd(Odd odd) throws IOException {
        return odd.url().openStream(); // bad
    }

    record Referred(URL url) {}

    static Referred referred(URL url) {
        return new Referred(url);
    }

    /** Whoever calls the reference may have another address. */
    static InputStream loadReferred(Referred referred) throws IOException {
        return referred.url().openStream(); // bad
    }

    static InputStream fileOrOther(String url) throws IOException {
        var address = url.isEmpty() ? Main.class.getResource("a.txt") : URI.create(url).toURL();
        return address.openStream(); // bad
    }

    static InputStream fileOrNull(String url) throws IOException {
        URL address = null;
        if (url.isEmpty()) {
            address = Main.class.getResource("a.txt");
        }
        return address == null ? null : address.openStream();
    }

    static void useGiven(String url) throws IOException {
        loadGiven(found(Main.class.getResource("a.txt")));
        loadMixed(mixed(Main.class.getResource("a.txt")));
        loadMixed(mixed(URI.create(url).toURL()));
        odd(Main.class.getResource("a.txt"), 3);
        zeroth(url);
        java.util.function.Function<URL, Referred> function = Main::referred;
        loadReferred(function.apply(URI.create(url).toURL()));
        loadReferred(referred(Main.class.getResource("a.txt")));
        System.out.println(fileOrOther(url) + "" + fileOrNull(url));
    }

    static void zeroth(String url) throws IOException {
        even(URI.create(url).toURL(), 3);
    }

    static int connect(String url) throws IOException {
        var connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setReadTimeout(5000);
        return connection.getResponseCode();
    }

    public static void main(String[] args) throws IOException {
        useGiven("a");
        System.out.println(forever("a") + "" + limited("a") + given(HttpRequest.newBuilder()) + client()
                + limitedClient("") + open("a") + resource() + connect("a") + resources() + load(origin()) + home(endpoint("a")) + logo(endpoint("a")) + either("a"));
    }
}
