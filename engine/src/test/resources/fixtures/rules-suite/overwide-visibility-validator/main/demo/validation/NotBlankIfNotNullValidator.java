package demo.validation;

import jakarta.validation.ConstraintValidator;

public class NotBlankIfNotNullValidator implements ConstraintValidator<NotBlankIfNotNull, String> {
    public NotBlankIfNotNullValidator() {}

    @Override
    public boolean isValid(String value) {
        return value == null || !value.isBlank();
    }
}
