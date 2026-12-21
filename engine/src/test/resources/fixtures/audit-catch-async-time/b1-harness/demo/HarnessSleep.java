package demo;

public final class HarnessSleep {
    void sleepAndAssert() throws Exception {
        Thread.sleep(50);
        if (System.getProperty("x") == null) {
            throw new AssertionError();
        }
    }
}
