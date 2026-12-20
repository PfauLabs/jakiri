package io.pfaulabs.jakiri.core;

import java.io.Serial;

/**
 * Expected user, configuration, or build-model error that terminates jakiri with exit code 2.
 */
public final class ToolError extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public ToolError(String message) {
        super(message);
    }

    public ToolError(String message, Throwable cause) {
        super(message, cause);
    }
}
