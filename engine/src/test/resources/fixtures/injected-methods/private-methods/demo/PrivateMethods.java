package demo;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class PrivateMethods {
    static final class Helper {
        private final BooleanSupplier ready;
        private final Consumer<String> send;

        Helper(BooleanSupplier ready, Consumer<String> send) {
            this.ready = ready;
            this.send = send;
        }

        void run(String msg) {
            if (ready.getAsBoolean()) {
                send.accept(msg);
            }
        }
    }

    static final class LambdaHelper {
        private final BooleanSupplier ready;
        private final Consumer<String> send;

        LambdaHelper(BooleanSupplier ready, Consumer<String> send) {
            this.ready = ready;
            this.send = send;
        }

        void run(String msg) {
            if (ready.getAsBoolean()) {
                send.accept(msg);
            }
        }
    }

    static final class MixedHelper {
        private final BooleanSupplier ready;
        private final Consumer<String> send;

        MixedHelper(BooleanSupplier ready, Consumer<String> send) {
            this.ready = ready;
            this.send = send;
        }

        void run(String msg) {
            if (ready.getAsBoolean()) {
                send.accept(msg);
            }
        }
    }

    static final class FlaggedHelper {
        private final BooleanSupplier ready;
        private final Consumer<String> send;

        FlaggedHelper(BooleanSupplier ready, Consumer<String> send) {
            this.ready = ready;
            this.send = send;
        }

        void run(String msg) {
            if (ready.getAsBoolean()) {
                send.accept(msg);
            }
        }
    }

    private boolean isPrivateReady() {
        return true;
    }

    private void sendPrivate(String msg) {
        System.out.println(msg);
    }

    boolean isPackageReady() {
        return true;
    }

    void sendPackage(String msg) {
        System.out.println(msg);
    }

    void wireAll() {
        new Helper(this::isPrivateReady, this::sendPrivate).run("a");
        new LambdaHelper(() -> isPrivateReady(), s -> sendPrivate(s)).run("b");
        new MixedHelper(this::isPrivateReady, this::sendPackage).run("c");
        new FlaggedHelper(this::isPackageReady, this::sendPackage).run("d");
    }

    public static void main(String[] args) {
        new PrivateMethods().wireAll();
    }
}
