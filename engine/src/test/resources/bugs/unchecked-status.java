package demo;

import java.net.URI;
import java.net.http.*;
import java.net.http.HttpResponse.BodyHandlers;

public final class Main {
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    static String direct(HttpRequest request) throws Exception {
        return CLIENT.send(request, BodyHandlers.ofString()).body(); // bad
    }

    static String checked(HttpRequest request) throws Exception {
        var response = CLIENT.send(request, BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("status " + response.statusCode());
        }
        return response.body();
    }

    private static HttpResponse<String> send(HttpRequest request) throws Exception {
        return CLIENT.send(request, BodyHandlers.ofString());
    }

    static String throughHelper(HttpRequest request) throws Exception {
        return send(request).body(); // bad
    }

    static String checkedThroughHelper(HttpRequest request) throws Exception {
        var response = send(request);
        return isFine(response) ? response.body() : "";
    }

    private static boolean isFine(HttpResponse<?> response) {
        return response.statusCode() < 400;
    }

    static String checkedByHandler(HttpRequest request) throws Exception {
        return CLIENT.send(request, i -> {
            if (i.statusCode() != 200) {
                throw new IllegalStateException();
            }
            return HttpResponse.BodySubscribers.replacing("");
        }).body();
    }

    static void ping(HttpRequest request) throws Exception {
        CLIENT.send(request, BodyHandlers.discarding());
    }

    public static void main(String[] args) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(args[0])).build();
        System.out.println(direct(request) + checked(request) + throughHelper(request) + checkedThroughHelper(request));
        System.out.println(checkedByHandler(request));
        ping(request);
    }
}
