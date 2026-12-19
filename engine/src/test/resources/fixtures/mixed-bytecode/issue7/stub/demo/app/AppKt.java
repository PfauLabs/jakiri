package demo.app;

import demo.bridge.ConsoleNotifier;
import demo.bridge.Notifier;

public final class AppKt {
    public static void main(String[] args) {
        Notifier notifier = new ConsoleNotifier();
        notifier.send("hello");
        Notifier noop = msg -> {};
        noop.send("bye");
    }
}
