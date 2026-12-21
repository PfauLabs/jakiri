package demo;

import java.io.IOException;
import java.util.List;

public final class App {
    interface SimpleLog {
        void warn(String msg);

        void warn(String msg, Throwable t);

        void error(String msg);

        void error(String msg, Throwable t);
    }

    interface Reporter {
        void report(String msg);
    }

    private final SimpleLog log;
    private final SimpleLog appLogging;
    private final Reporter reporter;

    public App(SimpleLog log, SimpleLog appLogging, Reporter reporter) {
        this.log = log;
        this.appLogging = appLogging;
        this.reporter = reporter;
    }

    private SimpleLog logging() {
        return appLogging;
    }

    private SimpleLog getLogging() {
        return appLogging;
    }

    private static void work() throws Exception {
        throw new Exception("boom");
    }

    private static void ioWork() throws IOException {
        throw new IOException("io");
    }

    // --- Flagged cases (C1 + C2) ---

    String badBroadExceptionMessageOnlyLogThenNull() {
        try {
            work();
            return "ok";
        } catch (Exception e) {
            log.warn("failed: " + e.getMessage());
            return null;
        }
    }

    boolean badRuntimeExceptionMessageOnlyLogThenFalse() {
        try {
            work();
            return true;
        } catch (RuntimeException e) {
            log.error("runtime failed");
            return false;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    List<String> badThrowableMessageOnlyLogThenEmptyList() {
        try {
            work();
            return List.of("a");
        } catch (Throwable t) {
            log.warn("throwable failed");
            return List.of();
        }
    }

    void badLoggingFieldMessageOnlyLog() {
        try {
            work();
        } catch (Exception e) {
            appLogging.warn("failed: " + e.getMessage());
        }
    }

    void badLoggingAccessorMessageOnlyLog() {
        try {
            work();
        } catch (Exception e) {
            logging().error("failed: " + e.getMessage());
        }
    }

    String badGetLoggingAccessorMessageOnlyLogThenNull() {
        try {
            work();
            return "ok";
        } catch (Exception e) {
            getLogging().warn("failed: " + e.getMessage());
            return null;
        }
    }

    // --- Clean cases ---

    String okBroadExceptionLogsThrowableThenNull() {
        try {
            work();
            return "ok";
        } catch (Exception e) {
            log.warn("failed", e);
            return null;
        }
    }

    String okNarrowIoExceptionMessageOnlyLogThenNull() {
        try {
            ioWork();
            return "ok";
        } catch (IOException e) {
            log.warn("missing: " + e.getMessage());
            return null;
        }
    }

    final class OkBoundaryWorker implements Runnable {
        @Override
        public void run() {
            try {
                work();
            } catch (Exception e) {
                log.warn("boundary failed");
                return;
            }
        }
    }

    boolean okIsValidIntProbe(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            log.warn("not an int");
            return false;
        }
    }

    void okLoggingFieldPassesThrowable() {
        try {
            work();
        } catch (Exception e) {
            appLogging.warn("failed", e);
        }
    }

    String okGetLoggingAccessorPassesThrowableThenNull() {
        try {
            work();
            return "ok";
        } catch (Exception e) {
            getLogging().error("failed", e);
            return null;
        }
    }

    String okHasErrorHandlerPlusMessageOnlyLog() {
        try {
            work();
            return "ok";
        } catch (Exception e) {
            log.warn("failed");
            reporter.report("bad");
            return null;
        }
    }
}
