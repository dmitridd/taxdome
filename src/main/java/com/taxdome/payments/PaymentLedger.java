package com.taxdome.payments;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.taxdome.payments.FirmBalanceRepository.FirmBalance;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves the money for an approved batch: debits the payer, credits the payees and records the payments.
 * Must run in the same transaction as {@link BulkPaymentService#checkPayerBalance}, which holds the firm locks.
 */
@Component
@RequiredArgsConstructor
public class PaymentLedger {

    private final FirmBalanceRepository firmBalanceRepository;
    private final PaymentRepository paymentRepository;

    /**
     *
     * Debits money from the payer, credits payee and adds the payment all
     * in single transaction.
     */
    @Transactional
    public String record(ValidatedPaymentsBatch batch, Map<String, FirmBalance> lockedFirms) {
        FirmBalance payer = lockedFirms.get(batch.payerFirmUuid());
        // Still a conditional UPDATE, as defence in depth: it can only fail if the caller skipped the balance check.
        if (!firmBalanceRepository.debitIfSufficient(payer.id(), batch.totalAmountInCents())) {
            throw new IllegalStateException("Debit of firm " + payer.uuid() + " failed after a successful balance check");
        }

        Map<Long, Long> creditsByFirmId = new HashMap<>();
        for (ValidatedPaymentsBatch.Payment p : batch.payments()) {
            creditsByFirmId.merge(lockedFirms.get(p.payeeFirmUuid()).id(), p.amountInCents(), Math::addExact);
        }
        firmBalanceRepository.creditAll(creditsByFirmId);

        String batchId = UUID.randomUUID().toString();
        paymentRepository.insertAll(batchId, batch.payerFirmUuid(), batch.payments());
        return batchId;
    }
}
