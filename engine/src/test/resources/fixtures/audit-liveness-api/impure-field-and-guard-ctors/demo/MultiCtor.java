package demo;

final class MultiCtor {
    private final int v;

    MultiCtor() {
        this.v = 0;
    }

    MultiCtor(int v) {
        this.v = v;
    }

    int value() {
        return v;
    }
}
