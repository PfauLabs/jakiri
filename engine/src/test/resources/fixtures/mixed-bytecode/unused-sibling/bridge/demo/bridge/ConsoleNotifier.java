package demo.bridge;

public final class ConsoleNotifier implements Notifier {
    @Override
    public void send(String message) {
        System.out.println(message);
    }

    @Override
    public void unusedMethod() {}
}
