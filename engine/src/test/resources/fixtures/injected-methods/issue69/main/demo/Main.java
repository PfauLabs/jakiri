package demo;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

public final class Main {
    record Batch(List<String> events, long sentAt) {}

    static final class CoreLink {
        private final String address;

        CoreLink(String address) {
            this.address = address;
        }

        boolean ready() {
            return !address.isEmpty();
        }

        CompletableFuture<Boolean> send(Batch batch) {
            return CompletableFuture.completedFuture(!batch.events().isEmpty());
        }
    }

    static final class Shipper {
        private final BooleanSupplier ready;
        private final Function<Batch, CompletableFuture<Boolean>> send;
        private final LongSupplier now;

        Shipper(BooleanSupplier ready, Function<Batch, CompletableFuture<Boolean>> send, LongSupplier now) {
            this.ready = ready;
            this.send = send;
            this.now = now;
        }

        void ship(List<String> events) {
            if (!ready.getAsBoolean()) {
                return;
            }
            send.apply(new Batch(events, now.getAsLong())).join();
        }
    }

    public static void main(String[] args) {
        CoreLink link = new CoreLink("core:2107");
        new Shipper(link::ready, link::send, System::currentTimeMillis).ship(List.of("hit"));
    }
}
