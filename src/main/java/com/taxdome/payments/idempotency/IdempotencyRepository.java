package com.taxdome.payments.idempotency;

import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class IdempotencyRepository {

    private final JdbcClient jdbcClient;

    /**
     * Reserves the key for the current transaction by inserting its row.
     * <p>
     * If another transaction inserted the same key and has not finished yet, the database makes this insert wait on
     * the primary key until that transaction commits (we then get a duplicate key) or rolls back (we then get the
     * key). Duplicate requests that arrive at the same moment are therefore processed one after another, never twice.
     *
     * @return {@code true} if this transaction now owns the key, {@code false} if the key was already used
     */
    public boolean tryClaim(String payerFirmUuid, String key) {
        try {
            jdbcClient.sql("""
                            INSERT INTO idempotency_keys (payer_firm_uuid, idempotency_key)
                            VALUES (:payer, :key)
                            """)
                    .param("payer", payerFirmUuid)
                    .param("key", key)
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    public Optional<IdempotencyRecord> find(String payerFirmUuid, String key) {
        return jdbcClient.sql("""
                        SELECT outcome, batch_id, payments_count, total_cents
                        FROM idempotency_keys
                        WHERE payer_firm_uuid = :payer AND idempotency_key = :key
                        """)
                .param("payer", payerFirmUuid)
                .param("key", key)
                .query((rs, n) -> new IdempotencyRecord(
                        rs.getString("outcome") == null ? null : IdempotencyRecord.Outcome.valueOf(rs.getString("outcome")),
                        rs.getString("batch_id"),
                        rs.getObject("payments_count", Integer.class),
                        rs.getObject("total_cents", Long.class)))
                .optional();
    }

    public void complete(String payerFirmUuid, String key, IdempotencyRecord.Outcome outcome,
                         String batchId, Integer paymentsCount, Long totalCents) {
        jdbcClient.sql("""
                        UPDATE idempotency_keys
                        SET outcome = :outcome, batch_id = :batchId, payments_count = :count, total_cents = :total
                        WHERE payer_firm_uuid = :payer AND idempotency_key = :key
                        """)
                .param("outcome", outcome.name())
                .param("batchId", batchId)
                .param("count", paymentsCount)
                .param("total", totalCents)
                .param("payer", payerFirmUuid)
                .param("key", key)
                .update();
    }
}
