-- V1: исходная схема по §5 карты задачи (docs/TASK_MAP.md).
-- PostgreSQL 16. Все перечисления — PG enum'ы (Hibernate-сущности появятся в Wave 2+).

-- ===== Enum'ы (§4.3) =====

CREATE TYPE session_state AS ENUM (
    'IDLE', 'AWAITING_INTENT', 'SEARCH_PRESENTED', 'AWAITING_PAYMENT_DETAILS',
    'DRAFT_CREATED', 'AWAITING_CONFIRMATION', 'AWAITING_CLARIFICATION',
    'EXECUTED', 'EXPIRED', 'CANCELLED'
);

CREATE TYPE draft_status AS ENUM (
    'DRAFT', 'AWAITING_CONFIRMATION', 'CONFIRMED', 'EXECUTING',
    'EXECUTED', 'REJECTED_BY_USER', 'CANCELLED', 'EXPIRED'
);

CREATE TYPE confirmation_state AS ENUM (
    'NOT_REQUESTED', 'REQUESTED', 'GRANTED', 'DENIED', 'SILENT_TIMEOUT'
);

CREATE TYPE step_status AS ENUM (
    'PENDING', 'RUNNING', 'DONE', 'EMPTY',
    'FAILED_RETRYABLE', 'FAILED_FATAL', 'SKIPPED_NEEDS_INPUT'
);

CREATE TYPE fact_source AS ENUM (
    'API_FACT', 'USER_INPUT', 'ASSUMPTION', 'LLM_INFERENCE'
);

-- ===== Сессии и чат (§5.1) =====

CREATE TABLE chat_session (
    id                UUID PRIMARY KEY,
    channel           TEXT NOT NULL CHECK (channel IN ('web', 'telegram')),
    external_chat_id  TEXT NOT NULL,
    state             session_state NOT NULL DEFAULT 'IDLE',
    last_intent       TEXT,
    pending_question  TEXT,
    pending_step      TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (channel, external_chat_id)
);

CREATE TABLE trace_step (
    id           BIGSERIAL PRIMARY KEY,
    session_id   UUID NOT NULL REFERENCES chat_session (id),
    seq          INT NOT NULL,
    intent       TEXT,
    step_type    TEXT,
    status       step_status NOT NULL DEFAULT 'PENDING',
    started_at   TIMESTAMPTZ,
    finished_at  TIMESTAMPTZ,
    latency_ms   INT
);

CREATE TABLE chat_message (
    id          BIGSERIAL PRIMARY KEY,
    session_id  UUID NOT NULL REFERENCES chat_session (id),
    role        TEXT NOT NULL CHECK (role IN ('user', 'agent', 'system', 'tool')),
    content     TEXT NOT NULL,
    structured  JSONB,
    step_id     BIGINT REFERENCES trace_step (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_msg_session_ts ON chat_message (session_id, created_at);

-- ===== Трейс / аудит (§5.3) =====

CREATE TABLE trace_api_call (
    id               BIGSERIAL PRIMARY KEY,
    step_id          BIGINT NOT NULL REFERENCES trace_step (id),
    operation        TEXT NOT NULL,
    request_body     JSONB,
    response_body    JSONB,
    envelope_status  TEXT,
    error_code       TEXT,
    is_mock          BOOLEAN NOT NULL DEFAULT true,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE trace_evidence (
    id          BIGSERIAL PRIMARY KEY,
    step_id     BIGINT NOT NULL REFERENCES trace_step (id),
    field       TEXT NOT NULL,
    value       TEXT,
    source      fact_source NOT NULL,
    origin      TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ===== Черновик платежа и подтверждение (§5.2) =====

CREATE TABLE payment_draft (
    id               UUID PRIMARY KEY,
    session_id       UUID NOT NULL REFERENCES chat_session (id),
    status           draft_status NOT NULL DEFAULT 'DRAFT',
    account_id       TEXT NOT NULL,
    amount_minor     BIGINT NOT NULL CHECK (amount_minor > 0),
    currency         CHAR(3) NOT NULL,
    recipient_unp    TEXT NOT NULL,
    recipient_name   TEXT NOT NULL,
    purpose          TEXT NOT NULL,
    idempotency_key  UUID NOT NULL UNIQUE,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ NOT NULL
);

CREATE TABLE payment_confirmation (
    id                UUID PRIMARY KEY,
    draft_id          UUID NOT NULL REFERENCES payment_draft (id),
    state             confirmation_state NOT NULL DEFAULT 'NOT_REQUESTED',
    requested_at      TIMESTAMPTZ,
    resolved_at       TIMESTAMPTZ,
    resolved_by       TEXT,
    user_message_id   BIGINT REFERENCES chat_message (id),
    UNIQUE (draft_id, id)
);

-- Инвариант 2: на драфт максимум одна GRANTED;
-- payment_id банка пишется только в строку с state='GRANTED' (§5.2).
CREATE UNIQUE INDEX ux_conf_granted ON payment_confirmation (draft_id)
    WHERE state = 'GRANTED';
