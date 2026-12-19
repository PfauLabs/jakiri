package demo;

import java.time.Clock;
import java.time.Instant;

public class ClockTest {
    void testWithClock(Clock clock) {
        var t = Instant.now(clock);
        System.out.println(t);
    }
}
