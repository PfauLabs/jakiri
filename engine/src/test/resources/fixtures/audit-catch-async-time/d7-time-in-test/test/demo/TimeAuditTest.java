package demo;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

public final class TimeAuditTest {
    private static void assertTrue(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }

    // --- Clean cases (D7b + D7c + D7d) ---

    @Test
    void okAnonWorkersAndMethodRef() {
        var t = new Thread() {
            @Override
            public void run() {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        var r = new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        CompletableFuture.runAsync(this::okMethodRefOnlyWorker).join();
        assertTrue(t != null && r != null);
    }

    private void okMethodRefOnlyWorker() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void okPollingLoopsAndNanoTime(boolean ready, long deadline) throws Exception {
        for (int i = 0; i < 10 && !ready; i++) {
            Thread.sleep(10);
            assertTrue(System.nanoTime() < deadline);
        }
        for (int i = 0; !ready || i < 2; i++) {
            Thread.sleep(10);
        }
        while (!ready) {
            assertTrue(System.nanoTime() < deadline);
        }
        assertTrue(true);
    }

    // --- Flagged cases ---

    @Test
    void triggersBadHelpers() {
        CompletableFuture.runAsync(this::badMixedCallAndMethodRefWorker).join();
        badMixedCallAndMethodRefWorker();
        CompletableFuture.runAsync(this::badMethodRefWallClock).join();
        assertTrue(true);
    }

    private void badMixedCallAndMethodRefWorker() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void badMethodRefWallClock() {
        assertTrue(Instant.now().isAfter(Instant.EPOCH));
    }

    @Test
    void badFixedCountForLoopSleep() throws Exception {
        for (int i = 0; i < 5; i++) {
            Thread.sleep(100);
        }
        assertTrue(true);
    }

    @Test
    void badNanoTimeOutsideLoop(long deadline) {
        assertTrue(System.nanoTime() < deadline);
    }

    @Test
    void badInstantNowInWhileLoop(boolean ready, Instant limit) {
        while (!ready) {
            assertTrue(Instant.now().isBefore(limit));
        }
    }
}
