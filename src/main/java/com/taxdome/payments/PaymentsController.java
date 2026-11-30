package com.taxdome.payments;

import java.net.URI;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentsController {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    private final BulkPaymentProcessor bulkPaymentProcessor;
    /**
     * Pays every payee in the request from the payer's balance, all or nothing.
     * <p>
     * Send an {@code Idempotency-Key} header (e.g. a UUID generated per bulk payment) to make retries safe: a repeat of
     * the same request with the same key returns the original result, marked with {@code Idempotent-Replayed: true},
     * and does not pay again. Keys are scoped to the paying firm.
     * <ul>
     *   <li>201 – all payments recorded, payer debited, payees credited</li>
     *   <li>400 – malformed JSON or Bean Validation failure (field errors listed in {@code errors})</li>
     *   <li>404 – payer or a payee does not exist</li>
     *   <li>409 – a request with the same Idempotency-Key is still in progress</li>
     *   <li>422 – payer's balance does not cover the whole batch; nothing is paid</li>
     *   <li>503 – could not get the firm's balance lock in time (heavy contention); safe to retry</li>
     * </ul>
     */
    @PostMapping("/bulk")
    public ResponseEntity<PaymentsBatchResponse> bulkPay(
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false)
            @Size(min = 1, max = 255)
            @Pattern(regexp = "[\\x21-\\x7E]+", message = "must contain only visible ASCII characters")
            @Nullable String idempotencyKey,
            @Valid @RequestBody PaymentsBatchRequest request) {

        BulkPaymentOutcome result = bulkPaymentProcessor.process(ValidatedPaymentsBatch.from(request), idempotencyKey);
        return switch (result) {
            case BulkPaymentOutcome.Paid paid -> {
                var responseEntityBuilder = ResponseEntity.created(URI.create("/api/payments/batches/" + paid.response().batchId()));
                if (paid.replayed()) {
                    responseEntityBuilder.header(IDEMPOTENT_REPLAYED, "true");
                }
                yield responseEntityBuilder.body(paid.response());
            }
            case BulkPaymentOutcome.Denied denied -> ResponseEntity.status(HttpStatusCode.valueOf(422)).build();
        };
    }
}
