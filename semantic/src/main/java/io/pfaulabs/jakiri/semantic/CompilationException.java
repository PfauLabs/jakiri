package io.pfaulabs.jakiri.semantic;

import java.io.Serial;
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
    @Serial
    private static final long serialVersionUID = 1L;

    private final transient List<String> errors;

    CompilationException(String message, List<String> errors) {
        super(message);
        this.errors = List.copyOf(errors);
    }
}
