package demo;

import org.junit.jupiter.api.Test;

public final class MixedMainAndTest {
    public static void main(String[] args) throws Exception {
        Thread.sleep(50);
    }

    @Test
    void okRealTestCallingHelper() throws Exception {
        badHelperInMixedTestClass();
    }

    static void badHelperInMixedTestClass() throws Exception {
        Thread.sleep(50);
    }
}
