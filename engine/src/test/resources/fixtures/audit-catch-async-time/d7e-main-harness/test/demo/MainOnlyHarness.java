package demo;

public final class MainOnlyHarness {
    public static void main(String[] args) throws Exception {
        Thread.sleep(50);
        okHarnessHelper();
    }

    static void okHarnessHelper() throws Exception {
        Thread.sleep(50);
    }
}
