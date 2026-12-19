package demo;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;

public class AsyncApp {
    private static final LinkedBlockingQueue<String> Q = new LinkedBlockingQueue<>();

    public static void main(String[] args) {
        CompletableFuture.runAsync(() -> {
            try {
                Q.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Thread.ofVirtual().start(() -> {
            try {
                Q.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
