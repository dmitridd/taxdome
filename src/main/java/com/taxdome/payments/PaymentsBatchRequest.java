package com.taxdome.payments;

import java.util.List;

import com.taxdome.payments.validation.NoSelfPayment;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.UUID;
import org.hibernate.validator.constraints.UUID.LetterCase;

/**
 * Bulk payment request: one paying firm, many payees.
 */
@NoSelfPayment
public record PaymentsBatchRequest(

        @NotNull
        @UUID(letterCase = LetterCase.INSENSITIVE)
        String payerFirmUUID,

        @NotEmpty
        @Size(max = PaymentsBatchRequest.MAX_PAYMENTS)
        List<@NotNull @Valid PaymentsBatchPayeeDetails> paymentDetails) {

    public static final int MAX_PAYMENTS = 1_000;
}
