package demo;

import java.util.ArrayList;
import java.util.List;

public class App {
    private final List<String> deadLog = new ArrayList<>();
    private final List<String> externalSink;

    App(List<String> sink) {
        this.externalSink = sink;
    }

    void run() {
        deadLog.add("ignored");
        externalSink.add("observed");
    }

    public static void main(String[] args) {
        var out = new ArrayList<String>();
        new App(out).run();
        System.out.println(out.size());
    }
}
