package demo;

import java.io.IOException;

public final class ThrowsCtorCarrier {
    private final int x;

    public ThrowsCtorCarrier(int x) throws IOException {
        this.x = x;
    }

    public int x() {
        return x;
    }
}
