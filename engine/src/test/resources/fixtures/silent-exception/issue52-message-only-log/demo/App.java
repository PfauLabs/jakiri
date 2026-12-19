package demo;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.logging.Logger;

public final class App {
    private final Logger logger = Logger.getLogger("demo");

    @FunctionalInterface
    private interface Step {
        void handle() throws Exception;
    }

    // --- Flagged cases ---

    void badDirect(String input) {
        try {
            parse(input);
        } catch (Exception exception) {
            this.logger.warning("direct failed: " + exception.getMessage());
        }
    }

    void badConsumerLambda(String input) {
        later(input, value -> {
            try {
                parse(value);
            } catch (Exception exception) {
                this.logger.warning("lambda failed: " + exception.getMessage());
            }
        });
    }

    void badResponseCallbackLambda(String input) {
        CompletableFuture.completedFuture(input).thenAccept(resp -> {
            try {
                parse(resp);
            } catch (Exception exception) {
                this.logger.warning("resp failed: " + exception.getMessage());
            }
        });
    }

    private void run(Step step) {
        try {
            step.handle();
        } catch (Exception exception) {
            this.logger.warning("run failed: " + exception.getMessage());
        }
    }

    private void run() {
        try {
            parse("");
        } catch (Exception exception) {
            this.logger.warning("zero-arg run failed: " + exception.getMessage());
        }
    }

    private void badAttempt(Step step) {
        try {
            step.handle();
        } catch (Exception exception) {
            this.logger.warning("attempt failed: " + exception.getMessage());
        }
    }

    public static void main(String[] args) {
        var app = new App();
        later(args[0], value -> {
            try {
                parse(value);
            } catch (Exception exception) {
                app.logger.warning("main callback failed: " + exception.getMessage());
            }
        });
    }

    // --- Clean cases (true boundary entry points) ---

    final class OkRunnableWorker implements Runnable {
        @Override
        public void run() {
            try {
                parse("x");
            } catch (Exception exception) {
                logger.warning("worker failed: " + exception.getMessage());
            }
        }
    }

    final class OkThreadWorker extends Thread {
        @Override
        public void run() {
            try {
                parse("x");
            } catch (Exception exception) {
                logger.warning("thread failed: " + exception.getMessage());
            }
        }
    }

    void okExecutorLambda(ExecutorService executor, String input) {
        executor.execute(() -> {
            try {
                parse(input);
            } catch (Exception exception) {
                this.logger.warning("executor failed: " + exception.getMessage());
            }
        });
    }

    void okThreadLambda(String input) {
        new Thread(() -> {
            try {
                parse(input);
            } catch (Exception exception) {
                this.logger.warning("thread lambda failed: " + exception.getMessage());
            }
        }).start();
    }

    void okRunAsyncLambda(String input) {
        CompletableFuture.runAsync(() -> {
            try {
                parse(input);
            } catch (Exception exception) {
                this.logger.warning("async failed: " + exception.getMessage());
            }
        });
    }

    private static void later(String input, Consumer<String> callback) {
        callback.accept(input);
    }

    private static void parse(String input) throws Exception {
        if (input.isBlank()) {
            throw new Exception("blank");
        }
    }
}
