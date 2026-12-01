-- V2 (Wave 2): payment_id исполненного платежа (§5.2, инвариант 1).
-- Пишется ТОЛЬКО в строку с state='GRANTED' — теперь это гарантирует и сама БД.

ALTER TABLE payment_confirmation ADD COLUMN payment_id TEXT;

ALTER TABLE payment_confirmation ADD CONSTRAINT chk_payment_id_only_granted
    CHECK (state = 'GRANTED' OR payment_id IS NULL);
