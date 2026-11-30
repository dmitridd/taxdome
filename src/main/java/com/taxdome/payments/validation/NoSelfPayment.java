package com.taxdome.payments.validation;

import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * Cross-field rule on a bulk request: the paying firm must not appear among the payees.
 */
@Documented
@Target(TYPE)
@Retention(RUNTIME)
@Constraint(validatedBy = NoSelfPaymentValidator.class)
public @interface NoSelfPayment {

    String message() default "a firm cannot pay itself";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
