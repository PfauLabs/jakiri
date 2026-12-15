package io.github.onemorelint.jakiri.semantic;

import java.util.List;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * Thrown when javac reports compiler errors for the analyzed project.
 * jakiri never emits partial findings on code that does not compile.
 */
@Getter
@Accessors(fluent = true)
public final class CompilationException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient List<String> errors;

    public CompilationException(String message, List<String> errors) {
        super(message);
        this.errors = List.copyOf(errors);
    }
}
