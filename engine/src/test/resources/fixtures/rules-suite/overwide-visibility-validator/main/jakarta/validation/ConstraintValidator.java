package jakarta.validation;

public interface ConstraintValidator<A, T> {
    boolean isValid(T value);
}
