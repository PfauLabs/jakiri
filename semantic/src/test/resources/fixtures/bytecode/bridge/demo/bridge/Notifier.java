package demo.bridge;

@FunctionalInterface
public interface Notifier {
    void send(String message);
}
