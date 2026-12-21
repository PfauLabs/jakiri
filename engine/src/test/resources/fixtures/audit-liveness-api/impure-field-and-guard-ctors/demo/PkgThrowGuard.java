package demo;

final class PkgThrowGuard {
    PkgThrowGuard() {
        throw new UnsupportedOperationException("utility class");
    }

    static int add(int a, int b) {
        return a + b;
    }
}
