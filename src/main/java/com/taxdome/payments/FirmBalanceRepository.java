package com.taxdome.payments;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Balance operations on {@code firms} needed by bulk payments: locking, debiting and crediting.
 */
@Repository
@RequiredArgsConstructor
public class FirmBalanceRepository {

    private final JdbcClient jdbcClient;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    /** A firm's balance as read under its row lock. */
    public record FirmBalance(long id, String uuid, long balanceCents) {
    }

    /**
     * Loads the given firms and takes a row lock on each one ({@code SELECT ... FOR UPDATE}) until the surrounding
     * transaction ends. Must be called inside a transaction.
     * <p>
     * Every caller locks firms in the same global order (by id), all in one statement. Two transactions therefore
     * can never each hold a lock the other is waiting for, so "A pays B" and "B pays A" at the same time cannot
     * deadlock: one simply waits for the other.
     */
    public List<FirmBalance> lockByUuids(Collection<String> uuids) {
        if (uuids.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql("""
                        SELECT id, uuid, balance_cents
                        FROM firms
                        WHERE uuid IN (:uuids)
                        ORDER BY id
                        FOR UPDATE
                        """)
                .param("uuids", uuids)
                .query((rs, n) -> new FirmBalance(rs.getLong("id"), rs.getString("uuid"), rs.getLong("balance_cents")))
                .list();
    }

    /**
     * Atomically subtracts {@code amountInCents} from the firm's balance, but only if the balance covers it.
     *
     * @return {@code true} if the balance was debited, {@code false} if the funds were insufficient
     */
    public boolean debitIfSufficient(long firmId, long amountCents) {
        return jdbcClient.sql("""
                        UPDATE firms
                        SET balance_cents = balance_cents - :amount
                        WHERE id = :id AND balance_cents >= :amount
                        """)
                .param("id", firmId)
                .param("amount", amountCents)
                .update() == 1;
    }

    /**
     * Adds the given amounts to the balances of the given firms (firm id -> cents) in one JDBC batch.
     * The deltas are applied relative to the current balance, never as read-modify-write from Java.
     */
    public void creditAll(Map<Long, Long> amountsByFirmId) {
        SqlParameterSource[] params = new TreeMap<>(amountsByFirmId).entrySet().stream()
                .map(e -> new MapSqlParameterSource()
                        .addValue("id", e.getKey())
                        .addValue("amount", e.getValue()))
                .toArray(SqlParameterSource[]::new);
        namedJdbcTemplate.batchUpdate(
                "UPDATE firms SET balance_cents = balance_cents + :amount WHERE id = :id", params);
    }
}
