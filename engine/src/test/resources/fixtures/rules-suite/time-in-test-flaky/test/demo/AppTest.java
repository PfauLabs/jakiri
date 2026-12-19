package demo;

import java.time.Instant;

public class AppTest {
    static void assertTrue(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }

    void testFlaky(Instant expires, boolean ready) throws Exception {
        Thread.sleep(5);
        assertTrue(expires.isAfter(Instant.now()));
        // Fixture timestamp outside assertion -> silent
        var createdAt = Instant.now();
        System.out.println(createdAt);
        // Polling loop sleep -> silent
        while (!ready) {
            Thread.sleep(5);
        }
        // Background worker simulating slow work -> silent
        new Thread(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException ignored) {
            }
        });
    }
}
