package com.taxdome.payments;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PaymentRepository {

    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    /** Inserts all payments of a batch in a single JDBC batch round trip. */
    public void insertAll(String batchId, String payerFirmUuid, List<ValidatedPaymentsBatch.Payment> payments) {
        SqlParameterSource[] params = payments.stream()
                .map(p -> new MapSqlParameterSource()
                        .addValue("batchId", batchId)
                        .addValue("payer", payerFirmUuid)
                        .addValue("payee", p.payeeFirmUuid())
                        .addValue("amount", p.amountInCents())
                        .addValue("description", p.description()))
                .toArray(SqlParameterSource[]::new);
        namedJdbcTemplate.batchUpdate("""
                INSERT INTO payments (batch_id, payer_firm_id, payee_firm_id, amount_cents, description)
                VALUES (:batchId, :payer, :payee, :amount, :description)
                """, params);
    }
}
