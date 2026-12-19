package demo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

interface Reporter {
    void report(String message);

    void reportError(String message);

    void clear();
}

interface Sender {
    void sendMessage(String message);
}

interface CustomSink {
    void handle(Throwable t);

    void handleMessage(String message);
}

final class State {
    void reset() {}

    void markStale() {}
}

final class Conn {
    void close() {}
}

public class Parser {
    private final Reporter reporter;
    private final Sender sender;
    private final CustomSink sink;
    private final Map<String, Integer> cache = new HashMap<>();
    private final List<String> items = new ArrayList<>();
    private final State state = new State();
    private final Conn conn = new Conn();

    Parser(Reporter reporter, Sender sender, CustomSink sink) {
        this.reporter = reporter;
        this.sender = sender;
        this.sink = sink;
    }

    // --- Clean cases (error-reporting / messaging / exception-propagating calls) ---

    void okReportsToUser(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.reporter.report("not a number: " + text);
            return;
        }
    }

    void okReportsWithExceptionMessage(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.reporter.reportError("failed: " + e.getMessage());
            return;
        }
    }

    void okSendMessage(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.sender.sendMessage("invalid: " + text);
            return;
        }
    }

    void okPassesExceptionToCustomSink(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.sink.handle(e);
            return;
        }
    }

    void okPassesDerivedExceptionMessageToHelper(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            var msg = e.getMessage();
            this.sink.handleMessage(msg);
            return;
        }
    }

    // --- Flagged cases (cleanup / state-mutation calls that drop the failure) ---

    void badClearsCacheMap(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.cache.clear();
            return;
        }
    }

    void badResetsState(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.state.reset();
            return;
        }
    }

    void badClosesConnection(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.conn.close();
            return;
        }
    }

    void badRemovesFromList(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.items.remove(text);
            return;
        }
    }

    void badClearsEvenOnReporter(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.reporter.clear();
            return;
        }
    }

    void badUnrelatedHelperMutation(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            this.state.markStale();
            return;
        }
    }

    void badPlainReturn(String text) {
        try {
            cache.put(text, Integer.parseInt(text));
        } catch (Exception e) {
            return;
        }
    }

    String badLocalContainerWithExceptionMessage(String text) {
        try {
            return String.valueOf(Integer.parseInt(text));
        } catch (Exception e) {
            var list = new ArrayList<String>();
            list.add(e.getMessage());
            return null;
        }
    }
}
