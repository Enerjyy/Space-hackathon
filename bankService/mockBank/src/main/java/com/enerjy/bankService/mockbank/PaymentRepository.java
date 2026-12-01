package com.enerjy.bankService.mockbank;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Исполненные платежи mb_payments (MOCK_BANK_PLAN §5). UNIQUE(idempotency_key) —
 * дедупликация как у настоящего банка: повторный confirm → тот же paymentId.
 */
@Repository
@RequiredArgsConstructor
public class PaymentRepository {

    private final JdbcTemplate jdbc;

    /** Найти ранее исполненный платёж по idempotency_key. */
    public Optional<String> findPaymentIdByKey(UUID idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return jdbc.query(
                "SELECT payment_id FROM mb_payments WHERE idempotency_key = ?",
                (rs, n) -> rs.getString("payment_id"), idempotencyKey)
                .stream().findFirst();
    }

    /** Найти исполненный платёж по драфту (идемпотентность на уровне драфта). */
    public Optional<String> findPaymentIdByDraft(UUID draftId) {
        return jdbc.query(
                "SELECT payment_id FROM mb_payments WHERE draft_id = ?",
                (rs, n) -> rs.getString("payment_id"), draftId)
                .stream().findFirst();
    }

    /** Записать исполненный платёж. */
    public void insert(String paymentId, UUID draftId, UUID idempotencyKey) {
        jdbc.update(
                "INSERT INTO mb_payments (payment_id, draft_id, idempotency_key, status) "
                        + "VALUES (?, ?, ?, 'EXECUTED')",
                paymentId, draftId, idempotencyKey);
    }

    public void deleteAll() {
        jdbc.update("DELETE FROM mb_payments");
    }
}