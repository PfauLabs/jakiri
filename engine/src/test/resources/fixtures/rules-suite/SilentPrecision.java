package demo;

public class SilentPrecision {
    static class Logger {
        void warn(String msg, Throwable t) {}

        void error(String msg) {}
    }

    static final Logger log = new Logger();

    static void okBestEffortLog() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
            log.warn("best effort", e);
        }
    }

    static String okLoggedFallback() {
        try {
            return String.valueOf(Integer.parseInt("x"));
        } catch (Exception e) {
            log.warn("bad row", e);
            return null;
        }
    }

    static void okCommentedEmpty() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
            /* intentional fallback */
        }
    }

    static Object okAnonClone() {
        return new Cloneable() {
            @Override
            public Object clone() {
                try {
                    return super.clone();
                } catch (CloneNotSupportedException e) {
                    return null;
                }
            }
        };
    }

    static void okUninterruptibleLoop() {
        boolean interrupted = false;
        try {
            Thread.sleep(1);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static void badMessageOnlyLog() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
            log.error(e.getMessage());
        }
    }

    static void badPrintStackTrace() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    static void badBareEmpty() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
        }
    }

    static void badTodoEmpty() {
        try {
            Integer.parseInt("x");
        } catch (Exception e) {
            /* TODO handle */
        }
    }

    static String badSilentFallback() {
        try {
            return String.valueOf(Integer.parseInt("x"));
        } catch (Exception e) {
            return null;
        }
    }

    public static void main(String[] args) {
        okBestEffortLog();
        okLoggedFallback();
        okCommentedEmpty();
        okAnonClone();
        okUninterruptibleLoop();
        badMessageOnlyLog();
        badPrintStackTrace();
        badBareEmpty();
        badTodoEmpty();
        badSilentFallback();
    }
}
