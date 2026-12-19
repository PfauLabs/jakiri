package demo;

import java.time.Clock;
import java.time.Duration;
import java.util.Calendar;
import java.util.Date;

class ClockTest {
    void testLegacyClocks() throws Exception {
        Thread.sleep(Duration.ZERO);
        assert new Date().getTime() > 0;
        assert Calendar.getInstance().getTimeInMillis() > 0;
        assert Clock.systemUTC().millis() > 0;
    }
}
