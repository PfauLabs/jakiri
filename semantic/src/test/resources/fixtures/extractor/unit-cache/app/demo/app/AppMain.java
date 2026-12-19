package demo.app;

import demo.core.CoreApi;
import java.util.concurrent.CompletableFuture;

public class AppMain {
    public static void main(String[] args) {
        var api = new CoreApi("demo.core.CoreApi");
        CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
            }
        });
        System.out.println(api.format(1));
    }
}
