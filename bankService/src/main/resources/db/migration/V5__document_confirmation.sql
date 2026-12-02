-- V5: черновик документа и подтверждение (ADR-13).
-- Зеркало payment_draft/payment_confirmation для нового API банка.
-- Инвариант 1: банковский id документа пишется ТОЛЬКО в GRANTED-строку.

CREATE TABLE document_draft (
    id                     UUID PRIMARY KEY,
    session_id             UUID NOT NULL REFERENCES chat_session (id),
    client_id              BIGINT NOT NULL,
    bank_document_id       BIGINT NOT NULL,
    status                 draft_status NOT NULL DEFAULT 'DRAFT',
    account_number         TEXT NOT NULL,
    amount_minor           BIGINT NOT NULL CHECK (amount_minor > 0),
    currency               CHAR(3) NOT NULL,
    counterparty_id        TEXT NOT NULL,
    counterparty_unp       TEXT NOT NULL,
    counterparty_name      TEXT NOT NULL,
    counterparty_account   TEXT NOT NULL,
    counterparty_bank      TEXT,
    counterparty_bic       TEXT NOT NULL,
    purpose                TEXT NOT NULL,
    doc_number             TEXT NOT NULL,
    doc_date               DATE NOT NULL,
    idempotency_key        UUID NOT NULL UNIQUE,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at             TIMESTAMPTZ NOT NULL
);

CREATE TABLE document_confirmation (
    id                 UUID PRIMARY KEY,
    draft_id           UUID NOT NULL REFERENCES document_draft (id),
    state              confirmation_state NOT NULL DEFAULT 'NOT_REQUESTED',
    requested_at       TIMESTAMPTZ,
    resolved_at        TIMESTAMPTZ,
    resolved_by        TEXT,
    user_message_id    BIGINT REFERENCES chat_message (id),
    bank_document_id   BIGINT,
    UNIQUE (draft_id, id)
);

-- На драфт максимум одна GRANTED.
CREATE UNIQUE INDEX ux_doc_conf_granted ON document_confirmation (draft_id)
    WHERE state = 'GRANTED';

-- Банковский id подписанного документа — только в GRANTED-строке.
ALTER TABLE document_confirmation ADD CONSTRAINT chk_doc_bank_id_only_granted
    CHECK (state = 'GRANTED' OR bank_document_id IS NULL);
