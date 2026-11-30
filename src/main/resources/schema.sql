CREATE TABLE IF NOT EXISTS firms (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    uuid                    VARCHAR(36) NOT NULL UNIQUE,
    balance_cents           BIGINT NOT NULL,
    firm_name               TEXT   NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- Last line of defence: even a buggy code path can never overdraw a firm.
    CONSTRAINT chk_firms_balance_non_negative CHECK (balance_cents >= 0)
);

-- MERGE (not INSERT) so the script can be re-run against the same in-memory DB, e.g. by several test contexts.
MERGE INTO firms (id, firm_name, balance_cents, uuid) KEY (id)
VALUES (1, 'Pinecrest CPA Group', 5000000, '3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41'),
       (2, 'Lopez Bookkeeping', 50000, '8b2e4c71-0d3a-4f6e-b1c9-5a7d2e9f4c10'),
       (3, 'Nair Tax Services', 200000, 'e5f18b3c-2a9d-4c07-8e6b-1d4a7f9c3b25');

CREATE TABLE IF NOT EXISTS payments (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    batch_id                VARCHAR(36) NOT NULL,
    payer_firm_id           VARCHAR(36) NOT NULL,
    payee_firm_id           VARCHAR(36) NOT NULL,
    amount_cents            BIGINT NOT NULL CHECK (amount_cents > 0),
    description             TEXT   NOT NULL,
    created_at              TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_payments_batch_id ON payments (batch_id);

-- One row per (payer, Idempotency-Key). Created in the same transaction as the payments it guards, so a key is
-- either fully processed (row + outcome committed together with the money movement) or not used at all.
CREATE TABLE IF NOT EXISTS idempotency_keys (
    payer_firm_uuid         VARCHAR(36)  NOT NULL,
    idempotency_key         VARCHAR(255) NOT NULL,
    outcome                 VARCHAR(32),            -- PAID | INSUFFICIENT_FUNDS
    batch_id                VARCHAR(36),
    payments_count          INT,
    total_cents             BIGINT,
    created_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (payer_firm_uuid, idempotency_key)
);
