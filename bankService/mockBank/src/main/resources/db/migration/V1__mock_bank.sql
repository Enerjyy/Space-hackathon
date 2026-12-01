-- V1 (mockBank, MOCK_BANK_PLAN §5): схема мок-банка (БД mockbank).
-- Персистентное состояние: транзакции (сидируются), драфты, исполненные платежи.

-- 500 синтетических транзакций (fixed seed 0x5EED42, сидирование идемпотентно)
CREATE TABLE mb_transactions (
    txn_id           TEXT PRIMARY KEY,
    ts               TIMESTAMPTZ NOT NULL,
    amount_minor     BIGINT NOT NULL,
    currency         CHAR(3) NOT NULL,
    direction        TEXT NOT NULL,          -- IN | OUT
    counterparty_name TEXT NOT NULL,
    counterparty_unp TEXT,
    category         TEXT,
    account_id       TEXT NOT NULL,
    status           TEXT NOT NULL           -- BOOKED | PENDING
);
CREATE INDEX ix_mb_txn_account_ts ON mb_transactions (account_id, ts);

-- Драфты платежей (переживают рестарт)
CREATE TABLE mb_drafts (
    id               UUID PRIMARY KEY,
    session_id       UUID,
    status           TEXT NOT NULL,          -- DRAFT|AWAITING_CONFIRMATION|CONFIRMED|EXECUTED|REJECTED|CANCELLED|EXPIRED
    account_id       TEXT,
    amount_minor     BIGINT,
    currency         CHAR(3),
    recipient_unp    TEXT,
    recipient_name   TEXT,
    purpose          TEXT,
    idempotency_key  UUID,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ
);

-- Исполненные платежи (идемпотентность банка)
CREATE TABLE mb_payments (
    payment_id       TEXT PRIMARY KEY,
    draft_id         UUID NOT NULL,
    idempotency_key  UUID NOT NULL UNIQUE,  -- дедуп: повторный confirm → тот же paymentId
    status           TEXT NOT NULL,         -- EXECUTED
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);