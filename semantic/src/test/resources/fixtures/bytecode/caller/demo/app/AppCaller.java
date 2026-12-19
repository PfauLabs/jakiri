package demo.app;

import demo.bridge.BaseService;
import demo.bridge.ConsoleNotifier;
import demo.bridge.Notifier;

public final class AppCaller extends BaseService implements Notifier {
    private static final long LONG_CONST = 123456789012345L;
    private static final double DOUBLE_CONST = 3.1415926535;

    @Override
    public void start() {}

    @Override
    public void send(String message) {}

    public void run(Notifier n, String tag) {
        n.send(tag + LONG_CONST + DOUBLE_CONST);
        ConsoleNotifier c = new ConsoleNotifier("ok");
        String p = c.prefix;
        this.count = p.length();
        new BaseService.Nested().work(new int[] {1}, new String[][] {{"a"}});
        Notifier lambda = msg -> System.out.println(tag + msg);
        lambda.send("hi");
    }
}
