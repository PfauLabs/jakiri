package demo.domain;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class Shipper {
    private final BooleanSupplier ready;
    private final Consumer<String> send;

    public Shipper(BooleanSupplier ready, Consumer<String> send) {
        this.ready = ready;
        this.send = send;
    }

    public void ship(String msg) {
        if (ready.getAsBoolean()) {
            send.accept(msg);
        }
    }
}
