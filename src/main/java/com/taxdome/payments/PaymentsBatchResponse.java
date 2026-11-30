package com.taxdome.payments;

public record PaymentsBatchResponse(String batchId, String payerFirmUUID, int paymentsCount, String totalAmount) {
}
