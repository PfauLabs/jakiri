package demo;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.concurrent.CompletableFuture;

@Retention(RetentionPolicy.RUNTIME)
@interface CustomQuery {}

interface CustomCodec {}

interface PluginSpi {}

final class LegacyClient {
    static String callSync() {
        return "ok";
    }
}

class QueryDto {
    private String filter;

    QueryDto(String filter) {
        this.filter = filter;
    }
}

public class App {
    public static void main(String[] args) {
        send(new QueryDto("a"));
        Class<?> c = MyCodec.class;
        System.out.println(c.getName());
        CompletableFuture.supplyAsync(() -> LegacyClient.callSync());
    }

    static void send(@CustomQuery QueryDto q) {
        System.out.println(q.getClass().getName());
    }
}
