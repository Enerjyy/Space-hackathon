-- V2 (mockBank): новый API банка из архива (ADR-12).
-- Клиенты/счета/контрагенты/балансы/документы + история статусов + идемпотентность.
-- Данные сидируются из bank-api/fixtures (дословно) и bank-api/generated (×10).

CREATE TABLE mb_clients (
    id                    BIGINT PRIMARY KEY,
    name                  TEXT NOT NULL,
    unp                   TEXT NOT NULL,
    branch_id             INT NOT NULL,
    branch_bic            TEXT,
    branch_name           TEXT NOT NULL,
    type_id               INT,
    type_name_short       TEXT,
    type_description      TEXT,
    address               TEXT,
    country               TEXT,
    region                TEXT,
    zip                   TEXT,
    chief_name            TEXT,
    chief_phone           TEXT
);
CREATE INDEX ix_mb_clients_unp ON mb_clients (unp);

-- В архиве один счёт встречается у двух клиентов — сохраняем дословно,
-- поэтому ключ составной (client_id, account_number).
CREATE TABLE mb_client_accounts (
    client_id       BIGINT NOT NULL REFERENCES mb_clients (id),
    account_number  TEXT NOT NULL,
    PRIMARY KEY (client_id, account_number)
);
CREATE INDEX ix_mb_client_accounts_acc ON mb_client_accounts (account_number);

-- CP-007/CP-010 в архиве дублируются с разными счетами: ключ — суррогатный.
CREATE TABLE mb_counterparties (
    row_id           BIGSERIAL PRIMARY KEY,
    counterparty_id  TEXT NOT NULL,
    name             TEXT NOT NULL,
    unp              TEXT NOT NULL,
    account          TEXT NOT NULL,
    bank             TEXT NOT NULL,
    bic              TEXT NOT NULL,
    UNIQUE (counterparty_id, account)
);
CREATE INDEX ix_mb_counterparties_unp ON mb_counterparties (unp);

CREATE TABLE mb_client_counterparties (
    client_id     BIGINT NOT NULL REFERENCES mb_clients (id),
    row_id        BIGINT NOT NULL REFERENCES mb_counterparties (row_id),
    PRIMARY KEY (client_id, row_id)
);

CREATE TABLE mb_balances (
    client_id        BIGINT NOT NULL,
    account_number   TEXT NOT NULL,
    currency_code    TEXT NOT NULL,
    currency_alpha   TEXT NOT NULL,
    balance          NUMERIC(18, 2) NOT NULL,
    PRIMARY KEY (client_id, account_number)
);
CREATE INDEX ix_mb_balances_acc ON mb_balances (account_number);

CREATE TABLE mb_documents (
    id                          BIGINT PRIMARY KEY,
    client_id                   BIGINT NOT NULL REFERENCES mb_clients (id),
    doc_type                    TEXT NOT NULL,
    status_id                   INT NOT NULL,
    status_name                 TEXT NOT NULL,
    status_business_description TEXT,
    status_icon_name            TEXT,
    status_color                TEXT,
    customer_creator_id         BIGINT NOT NULL,
    post_client_creator_id      BIGINT,
    service_type                TEXT NOT NULL,
    is_favorite                 BOOLEAN NOT NULL DEFAULT FALSE,
    attributes                  JSONB NOT NULL DEFAULT '[]',
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_mb_documents_client ON mb_documents (client_id, id DESC);

CREATE TABLE mb_document_status_history (
    id           BIGSERIAL PRIMARY KEY,
    document_id  BIGINT NOT NULL REFERENCES mb_documents (id),
    status_id    INT NOT NULL,
    status_name  TEXT NOT NULL,
    reason       TEXT,
    changed_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Идемпотентность банка: X-Idempotency-Key -> сохранённый ответ операции.
CREATE TABLE mb_idempotency (
    key          TEXT PRIMARY KEY,
    operation    TEXT NOT NULL,
    document_id  BIGINT,
    response     JSONB NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Последовательность для новых документов (выше диапазона архива/генератора).
CREATE SEQUENCE mb_document_seq START WITH 30000001;
