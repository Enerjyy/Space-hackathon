-- V3 (Wave 5, Stage 1): NLU-кэш (docs/CACHE_PLAN.md §5).
-- Кэшируется ТОЛЬКО результат понимания запроса (intent + slots).
-- Инварианты кэша — CACHE_PLAN §6.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Глобальный кэш шаблонных фраз (без слотов, общие для всех пользователей)
CREATE TABLE nlu_cache_global (
    id            BIGSERIAL PRIMARY KEY,
    compact       TEXT NOT NULL,               -- lowercase, без пунктуации и пробелов
    norm_text     TEXT NOT NULL,               -- lowercase, одиночные пробелы (для trigram)
    intent        TEXT NOT NULL,
    slots         JSONB NOT NULL DEFAULT '[]' CHECK (slots = '[]'::jsonb),  -- всегда пусто
    hit_count     INT NOT NULL DEFAULT 0,
    model_version TEXT,                        -- версия NLU-модели/промпта
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (compact)                           -- сам запрос и есть ключ-индекс
);
CREATE INDEX ix_global_trgm ON nlu_cache_global USING gin (norm_text gin_trgm_ops);

-- Локальный кэш пользователя (со слотами, строгий scope)
CREATE TABLE nlu_cache_user (
    id            BIGSERIAL PRIMARY KEY,
    user_key      TEXT NOT NULL,               -- tg chat id (external_chat_id); веб позже — session id
    compact       TEXT NOT NULL,
    norm_text     TEXT NOT NULL,
    intent        TEXT NOT NULL,
    slots         JSONB NOT NULL,              -- recipient_unp, amount, ...
    hit_count     INT NOT NULL DEFAULT 0,
    expires_at    TIMESTAMPTZ NOT NULL,        -- TTL
    model_version TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_key, compact)
);
CREATE INDEX ix_user_trgm ON nlu_cache_user USING gin (norm_text gin_trgm_ops);
CREATE INDEX ix_user_key ON nlu_cache_user (user_key);

-- Справочник сущностей пользователя для детерминированной валидации (Stage 2, шаг 5)
CREATE TABLE user_entities (
    id             BIGSERIAL PRIMARY KEY,
    user_key       TEXT NOT NULL,
    entity_type    TEXT NOT NULL,              -- 'counterparty' | 'account'
    canonical_value TEXT NOT NULL,
    synonyms       JSONB NOT NULL DEFAULT '[]',
    UNIQUE (user_key, entity_type, canonical_value)
);

-- Источник факта для объяснимости: значение из кэша (CACHE_PLAN §6.7)
ALTER TYPE fact_source ADD VALUE IF NOT EXISTS 'CACHE_HIT';