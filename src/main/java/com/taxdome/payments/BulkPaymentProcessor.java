package com.taxdome.payments;

import com.taxdome.payments.BulkPaymentService.BalanceCheck;
import com.taxdome.payments.exception.IdempotencyKeyInProgressException;
import com.taxdome.payments.idempotency.IdempotencyRecord;
import com.taxdome.payments.idempotency.IdempotencyRepository;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs one bulk payment request in a single transaction:
 * <ol>
 *   <li>claim the {@code Idempotency-Key}, if any, or replay the stored result of an earlier request with it;</li>
 *   <li>{@link BulkPaymentService#checkPayerBalance}: lock the firms, check they exist and the payer can pay;</li>
 *   <li>if approved, {@link PaymentLedger#record}: debit, credit, store payments;</li>
 *   <li>store the outcome under the key.</li>
 * </ol>
 * Because all of this commits or rolls back together,
 * a key can never end up "used" without its payments, or the other way round.
 */
@Service
@RequiredArgsConstructor
public class BulkPaymentProcessor {

    private final BulkPaymentService bulkPaymentService;
    private final PaymentLedger paymentLedger;
    private final IdempotencyRepository idempotencyRepository;

    @Transactional
    public BulkPaymentOutcome process(ValidatedPaymentsBatch batch, @Nullable String idempotencyKey) {
        String payer = batch.payerFirmUuid();
        if (idempotencyKey != null && !idempotencyRepository.tryClaim(payer, idempotencyKey)) {
            return replay(batch, idempotencyKey);
        }

        BalanceCheck check = bulkPaymentService.checkPayerBalance(batch);
        BulkPaymentOutcome outcome;
        if (check.sufficient()) {
            String batchId = paymentLedger.record(batch, check.lockedFirms());
            outcome = new BulkPaymentOutcome.Paid(createPaymentBatchResponse(batchId, payer, batch.payments().size(), batch.totalAmountInCents()), false);
        } else {
            // Denied: nothing was written except the key row, so committing stores the 422 for later retries.
            outcome = new BulkPaymentOutcome.Denied(payer, false);
        }

        if (idempotencyKey != null) {
            switch (outcome) {
                case BulkPaymentOutcome.Paid p -> idempotencyRepository.complete(payer, idempotencyKey,
                        IdempotencyRecord.Outcome.PAID, p.response().batchId(),
                        batch.payments().size(), batch.totalAmountInCents());
                case BulkPaymentOutcome.Denied d -> idempotencyRepository.complete(payer, idempotencyKey,
                        IdempotencyRecord.Outcome.INSUFFICIENT_FUNDS, null, null, null);
            }
        }
        return outcome;
    }

    /**
     * Returns the stored result of the earlier request with this key. The request body is not compared: a key reused
     * with a different body still gets the original result.
     */
    private BulkPaymentOutcome replay(ValidatedPaymentsBatch batch, String key) {
        IdempotencyRecord stored = idempotencyRepository.find(batch.payerFirmUuid(), key)
                .orElseThrow(() -> new IdempotencyKeyInProgressException(key));
        return switch (stored.outcome()) {
            case PAID -> new BulkPaymentOutcome.Paid(
                    createPaymentBatchResponse(stored.batchId(), batch.payerFirmUuid(), stored.paymentsCount(), stored.totalCents()), true);
            case INSUFFICIENT_FUNDS -> new BulkPaymentOutcome.Denied(batch.payerFirmUuid(), true);
            case null -> throw new IdempotencyKeyInProgressException(key);
        };
    }

    private static PaymentsBatchResponse createPaymentBatchResponse(String batchId, String payer, int count, long totalCents) {
        return new PaymentsBatchResponse(batchId, payer, count, Money.format(totalCents));
    }
}
