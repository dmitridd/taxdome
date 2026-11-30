package com.taxdome.payments.idempotency;

/**
 * Stored result of a request made with an {@code Idempotency-Key}. {@code outcome} is {@code null} only inside the
 * transaction that is still processing the key; other transactions never see that state.
 */
public record IdempotencyRecord(Outcome outcome, String batchId, Integer paymentsCount, Long totalCents) {

    public enum Outcome {
        PAID,
        INSUFFICIENT_FUNDS
    }
}
