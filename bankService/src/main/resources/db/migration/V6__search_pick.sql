-- ADR-17 (Этап 3): предложенные варианты нечёткого поиска (кнопки выбора).
-- Когда FIND_ANYTHING нашёл несколько совпадений, они сохраняются пакетом,
-- а chat_session.pending_step = 'search.pick:<batch_id>' ждёт выбор пользователя.
-- TTL выбора — обычный механизм ConfirmationSweepJob (ADR-6): пакет старше TTL
-- закрывается, сессия сбрасывается.

CREATE TABLE search_offer (
    id BIGSERIAL PRIMARY KEY,
    batch_id UUID NOT NULL,
    session_id UUID NOT NULL REFERENCES chat_session (id),
    seq INT NOT NULL,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    source TEXT NOT NULL CHECK (source IN ('BANK', 'LOCAL')),
    title TEXT NOT NULL,
    fields JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (batch_id, seq)
);

CREATE INDEX idx_search_offer_batch ON search_offer (batch_id, seq);
CREATE INDEX idx_search_offer_session ON search_offer (session_id, created_at);
