package demo;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

public class CauseGuards {
    static int okParse(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ignore) {
            throw new IllegalArgumentException("Invalid integer: " + raw);
        }
    }

    static int unwrapCause(Future<Integer> f) {
        try {
            return f.get();
        } catch (ExecutionException e) {
            var cause = e.getCause();
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static int badErasure(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new RuntimeException(e.getMessage());
        }
    }

    public static void main(String[] args) {
        okParse("1");
        unwrapCause(null);
        badErasure("2");
    }
}
