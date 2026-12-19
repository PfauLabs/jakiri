package demo;

import java.util.List;
import java.util.concurrent.CompletableFuture;

class ShipperTest {
    void test() {
        new Main.Shipper(() -> true, b -> CompletableFuture.completedFuture(true), () -> 42L)
                .ship(List.of("x"));
    }
}
