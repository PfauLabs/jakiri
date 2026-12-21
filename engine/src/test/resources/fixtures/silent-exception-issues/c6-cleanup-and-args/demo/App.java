package demo;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@interface Scheduled {}

interface HttpServletResponse {
    void setStatus(int code);
}

interface RoutingContext {
    void end(String body);
}

final class McpProtocol {
    static String error(String msg) {
        return msg;
    }
}

final class PlainState {
    void touch() {}
}

public final class App {
    private final List<Object> items = new ArrayList<>();

    private static void work() throws Exception {
        throw new Exception("boom");
    }

    private static void prepare() {}

    private static void tooLarge(HttpServletResponse resp) {
        resp.setStatus(413);
    }

    private static void writeJson(RoutingContext ctx, String body) {
        ctx.end(body);
    }

    private static void writePayload(String payload) {}

    private static void mutatePlain(PlainState state) {
        state.touch();
    }

    // --- Clean cases (C6a + C6b) ---

    void okEmptyCatchInFinally() {
        try {
            prepare();
        } finally {
            try {
                work();
            } catch (Exception e) {
            }
        }
    }

    void okEmptyCatchSingleCleanupCall(Closeable conn) {
        try {
            conn.close();
        } catch (IOException e) {
        }
    }

    void okEmptyCatchSingleDeleteIfExists(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
        }
    }

    void closeResources(Closeable conn) {
        try {
            prepare();
            conn.close();
        } catch (IOException e) {
        }
    }

    void cleanupState(Closeable conn) {
        try {
            prepare();
            conn.close();
        } catch (IOException e) {
        }
    }

    void shutdownPool(Closeable conn) {
        try {
            prepare();
            conn.close();
        } catch (IOException e) {
        }
    }

    public static void main(String[] args) {
        try {
            work();
        } catch (Exception e) {
            System.err.println("Usage: app <arg>");
            return;
        }
    }

    void okHelperWithHttpResponseArg(HttpServletResponse response) {
        try {
            work();
        } catch (Exception e) {
            tooLarge(response);
            return;
        }
    }

    void okHelperWithRoutingContextArg(RoutingContext ctx) {
        try {
            work();
        } catch (Exception e) {
            writeJson(ctx, "err");
            return;
        }
    }

    void okHelperWithErrorFactoryArg() {
        try {
            work();
        } catch (Exception e) {
            writePayload(McpProtocol.error("bad"));
            return;
        }
    }

    // --- Flagged cases ---

    void badEmptyCatchMultiStmtWithCleanupInNormalMethod(Closeable conn) {
        try {
            work();
            conn.close();
        } catch (Exception e) {
        }
    }

    void closeWithoutCleanupCall() {
        try {
            work();
        } catch (Exception e) {
        }
    }

    final class BadRunnableEmpty implements Runnable {
        @Override
        public void run() {
            try {
                work();
            } catch (Exception e) {
            }
        }
    }

    @Scheduled
    void badScheduledEmpty() {
        try {
            work();
        } catch (Exception e) {
        }
    }

    void badNonReportingMutationWithResponseArg(HttpServletResponse response) {
        try {
            work();
        } catch (Exception e) {
            items.remove(response);
            return;
        }
    }

    void badPlainHelperArg(PlainState state) {
        try {
            work();
        } catch (Exception e) {
            mutatePlain(state);
            return;
        }
    }

    void badConsolePrintThenReturnInRegularMethod() {
        try {
            work();
        } catch (Exception e) {
            System.err.println("bad");
            return;
        }
    }
}

final class BadMainEmpty {
    public static void main(String[] args) {
        try {
            if (args.length == 0) {
                throw new Exception("missing");
            }
        } catch (Exception e) {
        }
    }
}

final class BadMainBareReturn {
    public static void main(String[] args) {
        try {
            if (args.length == 0) {
                throw new Exception("missing");
            }
        } catch (Exception e) {
            return;
        }
    }
}
