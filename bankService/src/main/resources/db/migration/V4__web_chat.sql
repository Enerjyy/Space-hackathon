-- Веб-чат (код чата из tsService-интеграции): сущности ChatMessage/Conversation/ButtonPress.
-- Префикс web_, т.к. chat_message уже занят таблицей трейса агента (V1, SessionRepository).
-- Раньше эти таблицы создавал Hibernate (ddl-auto=update); теперь схема ведётся Flyway.

CREATE TABLE web_conversation (
    id         UUID PRIMARY KEY,
    title      VARCHAR(255),
    user_id    VARCHAR(255),
    created_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ
);

CREATE INDEX idx_web_conversation_user ON web_conversation (user_id, updated_at DESC);

CREATE TABLE web_chat_message (
    id                 UUID PRIMARY KEY,
    conversation_id    UUID NOT NULL REFERENCES web_conversation (id),
    role               VARCHAR(16),
    text               TEXT,
    card_json          TEXT,
    keyboard_json      TEXT,
    keyboard_disabled  BOOLEAN NOT NULL DEFAULT FALSE,
    selected_button_id VARCHAR(255),
    status             VARCHAR(16),
    error_code         VARCHAR(255),
    created_at         TIMESTAMPTZ
);

CREATE INDEX idx_web_chat_message_conv ON web_chat_message (conversation_id, created_at);

CREATE TABLE web_button_press (
    id         UUID PRIMARY KEY,
    message_id UUID NOT NULL REFERENCES web_chat_message (id),
    button_id  VARCHAR(255),
    payload    TEXT,
    user_id    VARCHAR(255),
    created_at TIMESTAMPTZ,
    CONSTRAINT uq_web_button_press UNIQUE (message_id, button_id)
);
