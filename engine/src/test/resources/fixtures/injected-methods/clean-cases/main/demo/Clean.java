package demo;

import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

public final class Clean {
    static final class Box {
        int size() {
            return 1;
        }

        boolean ready() {
            return true;
        }

        void send(String s) {
            System.out.println(s);
        }

        void sendWithFlag(String s, boolean urgent) {
            System.out.println(s + urgent);
        }
    }

    // 1. Single callback parameter -> silent
    static final class SingleCallback {
        private final Consumer<String> onEvent;

        SingleCallback(Consumer<String> onEvent) {
            this.onEvent = onEvent;
        }

        void fire(String s) {
            onEvent.accept(s);
        }
    }

    // 2. Two methods of DIFFERENT instances -> silent
    static final class Diff {
        private final IntSupplier leftSize;
        private final IntSupplier rightSize;

        Diff(IntSupplier leftSize, IntSupplier rightSize) {
            this.leftSize = leftSize;
            this.rightSize = rightSize;
        }

        int delta() {
            return leftSize.getAsInt() - rightSize.getAsInt();
        }
    }

    // 3. One call site binds same receiver, another passes independent behavior -> silent
    static final class Strategy {
        private final BooleanSupplier check;
        private final Consumer<String> action;

        Strategy(BooleanSupplier check, Consumer<String> action) {
            this.check = check;
            this.action = action;
        }

        void run(String s) {
            if (check.getAsBoolean()) {
                action.accept(s);
            }
        }
    }

    // 4. Curried lambda adding constant argument -> silent
    static final class Curried {
        private final BooleanSupplier ready;
        private final Consumer<String> sendUrgent;

        Curried(BooleanSupplier ready, Consumer<String> sendUrgent) {
            this.ready = ready;
            this.sendUrgent = sendUrgent;
        }

        void run(String s) {
            if (ready.getAsBoolean()) {
                sendUrgent.accept(s);
            }
        }
    }

    // 5. Record value carrier -> silent
    record CallbackPair(BooleanSupplier ready, Consumer<String> send) {}

    // 6. Constructor referenced via ::new -> silent
    static final class FactoryTarget {
        final BooleanSupplier a;
        final Consumer<String> b;

        FactoryTarget(BooleanSupplier a, Consumer<String> b) {
            this.a = a;
            this.b = b;
        }
    }

    // 7. Instantiated only from tests -> silent
    static final class TestOnlyTarget {
        final BooleanSupplier a;
        final Consumer<String> b;

        TestOnlyTarget(BooleanSupplier a, Consumer<String> b) {
            this.a = a;
            this.b = b;
        }
    }

    // 8. Explicitly suppressed -> silent
    static final class Suppressed {
        final BooleanSupplier a;
        final Consumer<String> b;

        // jakiri-ignore[injected-methods]: intentional seam
        Suppressed(BooleanSupplier a, Consumer<String> b) {
            this.a = a;
            this.b = b;
        }
    }

    public static void main(String[] args) {
        var left = new Box();
        var right = new Box();
        new SingleCallback(left::send).fire("a");
        System.out.println(new Diff(left::size, right::size).delta());
        new Strategy(left::ready, left::send).run("a");
        new Strategy(() -> true, System.out::println).run("b");
        new Curried(left::ready, s -> left.sendWithFlag(s, true)).run("c");
        System.out.println(new CallbackPair(left::ready, left::send));
        BiFunction<BooleanSupplier, Consumer<String>, FactoryTarget> factory = FactoryTarget::new;
        System.out.println(factory.apply(left::ready, left::send));
        System.out.println(new Suppressed(left::ready, left::send));
    }
}
