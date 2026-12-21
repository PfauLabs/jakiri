package demo;

class ProtThrowGuard {
    protected ProtThrowGuard() {
        throw new AssertionError("no instances");
    }

    static int mul(int a, int b) {
        return a * b;
    }
}
