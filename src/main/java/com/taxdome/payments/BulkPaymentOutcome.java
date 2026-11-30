package com.taxdome.payments;

/**
 * Result of processing a bulk payment request. {@code replayed} is {@code true} when the result was not computed now
 * but returned from an earlier request with the same {@code Idempotency-Key}.
 */
public sealed interface BulkPaymentOutcome {
    /** All payments were made (201). */
    record Paid(PaymentsBatchResponse response) implements BulkPaymentOutcome {
    }

    /** The payer's balance did not cover the batch; nothing was paid (422). */
    record Denied(String payerFirmUuid) implements BulkPaymentOutcome {
    }
}
