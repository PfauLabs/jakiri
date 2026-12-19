package demo;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class ForwardingLambdas {
    static final class Db {
        boolean connected() {
            return true;
        }

        void write(String row) {
            System.out.println(row);
        }
    }

    static final class Worker {
        private final BooleanSupplier connected;
        private final Consumer<String> write;

        Worker(BooleanSupplier connected, Consumer<String> write) {
            this.connected = connected;
            this.write = write;
        }

        void run(String row) {
            if (connected.getAsBoolean()) {
                write.accept(row);
            }
        }
    }

    private final Db db = new Db();

    Worker makeFromField() {
        return new Worker(() -> this.db.connected(), row -> {
            db.write(row);
        });
    }

    static Worker makeFromLocal(Db other) {
        return new Worker(other::connected, row -> other.write(row));
    }
}
