package com.taxdome.payments;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.taxdome.payments.FirmBalanceRepository.FirmBalance;
import com.taxdome.payments.exception.FirmNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides whether a (structurally valid) bulk request can be paid: every firm must exist and the payer's balance
 * must cover the whole batch. It only checks; it never moves money.
 *
 * <h2>Concurrency</h2>
 * The check locks the payer and all payees ({@code SELECT ... FOR UPDATE}, in a fixed order) inside the
 * <em>caller's</em> transaction, which is why a transaction is mandatory. The locks are held until that transaction
 * ends, so the balance seen here cannot change before the caller debits it: no other request can spend the same
 * money in between. Ordered locking also means firms paying each other at the same time cannot deadlock.
 */
@Service
@RequiredArgsConstructor
public class BulkPaymentService {

    private final FirmBalanceRepository firmBalanceRepository;

    /**
     * @throws FirmNotFoundException if the payer or any payee does not exist
     */
    @Transactional
    public BalanceCheck checkPayerBalance(ValidatedPaymentsBatch batch) {
        Map<String, FirmBalance> firms = lockFirms(batch.involvedFirmUuids());
        long available = firms.get(batch.payerFirmUuid()).balanceCents();
        return new BalanceCheck(available >= batch.totalAmountInCents(), available, batch.totalAmountInCents(), firms);
    }

    private Map<String, FirmBalance> lockFirms(Set<String> uuids) {
        List<FirmBalance> locked = firmBalanceRepository.lockByUuids(uuids);
        Map<String, FirmBalance> byUuid = locked.stream()
                .collect(Collectors.toMap(FirmBalance::uuid, Function.identity()));
        if (byUuid.size() != uuids.size()) {
            List<String> missing = uuids.stream().filter(u -> !byUuid.containsKey(u)).sorted().toList();
            throw new FirmNotFoundException(missing);
        }
        return byUuid;
    }

    /**
     * Result of the check. {@code lockedFirms} are the firm rows locked for the rest of the transaction.
     */
    public record BalanceCheck(boolean sufficient, long availableCents, long requiredCents,
                               Map<String, FirmBalance> lockedFirms) {
    }
}
