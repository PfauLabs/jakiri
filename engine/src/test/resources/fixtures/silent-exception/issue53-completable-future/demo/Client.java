package demo;

import static java.util.concurrent.CompletableFuture.completedFuture;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.logging.Level;
import java.util.logging.Logger;

interface Remote {
    boolean lookup(String key);
}

interface Reporter {
    void report(String message);
}

public class Client {
    private final Remote remote;
    private final Reporter reporter;
    private final Logger logger = Logger.getLogger("demo");

    Client(Remote remote, Reporter reporter) {
        this.remote = remote;
        this.reporter = reporter;
    }

    // --- Flagged cases ---

    CompletableFuture<Boolean> badPrintThenCompletedFalse(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            e.printStackTrace();
            return CompletableFuture.completedFuture(false);
        }
    }

    CompletableFuture<Boolean> badSilentCompletedFalse(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    CompletableFuture<String> badSilentCompletedNull(String key) {
        try {
            return CompletableFuture.completedFuture(String.valueOf(this.remote.lookup(key)));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    CompletableFuture<List<String>> badSilentCompletedEmptyList(String key) {
        try {
            return CompletableFuture.completedFuture(List.of(String.valueOf(this.remote.lookup(key))));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(List.of());
        }
    }

    CompletableFuture<Optional<String>> badSilentCompletedOptionalEmpty(String key) {
        try {
            return CompletableFuture.completedFuture(Optional.of(String.valueOf(this.remote.lookup(key))));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    CompletionStage<Boolean> badSilentCompletedStageFalse(String key) {
        try {
            return CompletableFuture.completedStage(this.remote.lookup(key));
        } catch (RuntimeException e) {
            return CompletableFuture.completedStage(false);
        }
    }

    CompletionStage<String> badPrintThenCompletedStageNull(String key) {
        try {
            return CompletableFuture.completedStage(String.valueOf(this.remote.lookup(key)));
        } catch (RuntimeException e) {
            e.printStackTrace();
            return CompletableFuture.completedStage(null);
        }
    }

    CompletableFuture<Integer> badStaticImportCompletedFutureZero(String key) {
        try {
            return completedFuture(this.remote.lookup(key) ? 1 : 0);
        } catch (RuntimeException e) {
            return completedFuture(0);
        }
    }

    // --- Clean cases ---

    CompletableFuture<Boolean> okLoggedCompletedFalse(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "lookup failed", e);
            return CompletableFuture.completedFuture(false);
        }
    }

    CompletableFuture<Boolean> okReportedCompletedFalse(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            reporter.report("lookup failed: " + key);
            return CompletableFuture.completedFuture(false);
        }
    }

    CompletableFuture<Boolean> okFailedFuture(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    CompletableFuture<Boolean> okCompletedNonFallbackTrue(String key) {
        try {
            return CompletableFuture.completedFuture(this.remote.lookup(key));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(true);
        }
    }

    CompletableFuture<String> okCompletedNonFallbackString(String key) {
        try {
            return CompletableFuture.completedFuture(String.valueOf(this.remote.lookup(key)));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture("fallback-status");
        }
    }
}
