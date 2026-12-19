package demo.bridge;

public final class ConsoleNotifier implements Notifier {
    public final String prefix;

    public ConsoleNotifier(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public void send(String message) {}
}
