package com.taxdome.payments.exception;

/** A request with the same Idempotency-Key is still being processed. Maps to 409; retry shortly. */
public class IdempotencyKeyInProgressException extends RuntimeException {
    public IdempotencyKeyInProgressException(String key) {
        super("A request with Idempotency-Key '" + key + "' is still being processed, please retry");
    }
}
