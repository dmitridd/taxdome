package com.taxdome.payments;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A bulk request that already passed Bean Validation, converted into the domain form
 */
public record ValidatedPaymentsBatch(String payerFirmUuid, List<Payment> payments, long totalAmountInCents) {

    public record Payment(String payeeFirmUuid, long amountInCents, String description) {
    }

    public static ValidatedPaymentsBatch from(PaymentsBatchRequest request) {
        List<Payment> payments = request.paymentDetails().stream()
                .map(d -> new Payment(
                        normalizeUuid(d.payeeFirmUUID()),
                        d.amount().movePointRight(2).longValueExact(),
                        d.description().trim()))
                .toList();
        long total = payments.stream().mapToLong(Payment::amountInCents).reduce(0L, Math::addExact);
        return new ValidatedPaymentsBatch(normalizeUuid(request.payerFirmUUID()), payments, total);
    }

    /** Payer plus every distinct payee. */
    public Set<String> involvedFirmUuids() {
        return Stream.concat(Stream.of(payerFirmUuid), payments.stream().map(Payment::payeeFirmUuid))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String normalizeUuid(String uuid) {
        return uuid.trim().toLowerCase();
    }
}
