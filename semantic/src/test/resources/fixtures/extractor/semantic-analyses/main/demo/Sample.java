package demo;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

public class Sample {
    void catches() {
        try {
            Thread.sleep(1);
        } catch (InterruptedException e) {
        }
        try {
            throw new IOException("x");
        } catch (IOException e) {
            throw new IllegalStateException("fail: " + e.getMessage());
        }
    }

    void asyncWork() {
        CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
