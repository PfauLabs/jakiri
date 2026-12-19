package demo.app;

import demo.bridge.ConsoleNotifier;
import demo.bridge.Notifier;

public final class AppKt {
    public static void run() {
        Notifier n = new ConsoleNotifier();
        n.send("hello");
    }
}
