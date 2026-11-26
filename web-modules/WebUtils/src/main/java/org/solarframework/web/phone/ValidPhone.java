package org.solarframework.web.phone;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// a real telephone number written with its dial code; an empty one passes, so pair it with @NotBlank when it is required
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidPhone.Check.class)
public @interface ValidPhone {
    String message() default "That telephone number is not valid for the country chosen. Check the number and the country.";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};

    class Check implements ConstraintValidator<ValidPhone, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return Phone.isValid(value);
        }
    }
}
