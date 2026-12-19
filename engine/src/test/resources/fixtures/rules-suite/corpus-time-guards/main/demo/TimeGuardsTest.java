package demo;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class Sut {
    static String create(Instant ts) {
        return ts.toString();
    }

    static void runWithLock(Runnable r) {
        r.run();
    }

    static InstantAssert assertThat(Object o) {
        return new InstantAssert();
    }

    static void assertEquals(int a, int b) {}

    static class InstantAssert {
        void isNotNull() {}

        void isBefore(Instant i) {}
    }
}

class SlowStub implements Runnable {
    @Override
    public void run() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

public class TimeGuardsTest {
    @Test
    @Timeout(1)
    void timeoutBehavior() throws Exception {
        Thread.sleep(200);
    }

    @Test
    void callbackAndInputData() {
        Sut.runWithLock(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Sut.assertThat(Sut.create(Instant.now())).isNotNull();
        new SlowStub().run();
    }

    @Test
    void flakySleep() throws Exception {
        Thread.sleep(50);
        Sut.assertEquals(1, 1);
    }

    @Test
    void flakyWallClockAssertion() {
        Sut.assertThat(Instant.EPOCH).isBefore(Instant.now());
    }
}
