package com.taxdome.payments;

import java.math.BigDecimal;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.UUID;
import org.hibernate.validator.constraints.UUID.LetterCase;

/**
 * One payment inside a bulk request.
 *
 * @param amount        amount in currency units, e.g. {@code "125.50"} or {@code 125.5}; parsed as {@link BigDecimal}
 *                      so no precision is lost. At most 13 integer digits, so even a full batch of
 *                      {@value PaymentsBatchRequest#MAX_PAYMENTS} payments cannot overflow a {@code long} of cents.
 * @param payeeFirmUUID firm receiving the money
 * @param description   free-text reason, stored with the payment
 */
public record PaymentsBatchPayeeDetails(

        @NotNull
        @Positive
        @Digits(integer = 13, fraction = 2, message = "must have at most 13 integer digits and 2 decimal places")
        BigDecimal amount,

        @NotNull
        @UUID(letterCase = LetterCase.INSENSITIVE)
        String payeeFirmUUID,

        @NotBlank
        @Size(max = 500)
        String description) {
}
