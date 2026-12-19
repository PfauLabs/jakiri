package demo;

import org.mockito.Mock;
import org.mockito.Mockito;

class AppTest {
    @Mock
    ClockPort clock;

    void testMocks() {
        var gw = Mockito.mock(Gateway.class);
        gw.status();
        clock.tick();
    }
}
