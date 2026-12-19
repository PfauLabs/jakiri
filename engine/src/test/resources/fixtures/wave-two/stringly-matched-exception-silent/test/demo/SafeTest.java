package demo;

class SafeTest {
    void testBoom() {
        try {
            Safe.boom();
        } catch (IllegalStateException e) {
            if (!e.getMessage().contains("boom")) {
                throw new AssertionError();
            }
        }
    }
}
