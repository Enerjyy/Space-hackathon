package com.enerjy.bankService.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.enerjy.bankService.bank.DraftStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Доступ к payment_draft / payment_confirmation (§5.2).
 * Инвариант 1 поддерживается здесь и БД: payment_id пишется только
 * в строку с state = GRANTED (partial index + check-constraint V2).
 */
@Slf4j
@Service
public class PaymentRepository {

    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record DraftRow(UUID id, UUID sessionId, DraftStatus status, UUID idempotencyKey) {
    }

    public record ConfirmationRow(UUID id, UUID draftId, UUID sessionId, ConfirmationState state,
                                  java.time.Instant requestedAt, String paymentId) {
    }

    public UUID insertDraft(UUID sessionId, com.enerjy.bankService.bank.PaymentDraftDto draft) {
        UUID id = UUID.fromString(draft.draftId());
        jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, amount_minor, "
                        + "currency, recipient_unp, recipient_name, purpose, idempotency_key, expires_at) "
                        + "VALUES (?, ?, ?::draft_status, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, sessionId, draft.status().name(), draft.accountId(), draft.amountMinor(),
                draft.currency(), draft.recipientUnp(), draft.recipientName(), draft.purpose(),
                draft.idempotencyKey(), java.sql.Timestamp.from(draft.expiresAt()));
        return id;
    }

    public Optional<DraftRow> findDraft(UUID draftId) {
        return jdbc.query(
                "SELECT id, session_id, status, idempotency_key FROM payment_draft WHERE id = ?",
                (rs, n) -> new DraftRow(rs.getObject("id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        DraftStatus.valueOf(rs.getString("status")),
                        rs.getObject("idempotency_key", UUID.class)),
                draftId).stream().findFirst();
    }

    /** Последний драфт сессии (для CONFIRM_PAYMENT / идемпотентности повторного «да»). */
    public Optional<DraftRow> findLatestDraftBySession(UUID sessionId) {
        return jdbc.query(
                "SELECT id, session_id, status, idempotency_key FROM payment_draft "
                        + "WHERE session_id = ? ORDER BY created_at DESC LIMIT 1",
                (rs, n) -> new DraftRow(rs.getObject("id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        DraftStatus.valueOf(rs.getString("status")),
                        rs.getObject("idempotency_key", UUID.class)),
                sessionId).stream().findFirst();
    }

    public void updateDraftStatus(UUID draftId, com.enerjy.bankService.bank.DraftStatus status) {
        jdbc.update("UPDATE payment_draft SET status = ?::draft_status, updated_at = now() WHERE id = ?",
                status.name(), draftId);
    }

    /** Создать подтверждение в состоянии REQUESTED (ждём явного «да»). */
    public UUID insertConfirmation(UUID draftId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO payment_confirmation (id, draft_id, state, requested_at) "
                        + "VALUES (?, ?, 'REQUESTED'::confirmation_state, now())",
                id, draftId);
        return id;
    }

    /** Последнее подтверждение драфта. */
    public Optional<ConfirmationRow> findLatestConfirmation(UUID draftId) {
        return jdbc.query(
                "SELECT c.id, c.draft_id, d.session_id, c.state, c.requested_at, c.payment_id "
                        + "FROM payment_confirmation c JOIN payment_draft d ON d.id = c.draft_id "
                        + "WHERE c.draft_id = ? ORDER BY c.requested_at DESC LIMIT 1",
                (rs, n) -> new ConfirmationRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("draft_id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        ConfirmationState.valueOf(rs.getString("state")),
                        rs.getTimestamp("requested_at").toInstant(),
                        rs.getString("payment_id")),
                draftId).stream().findFirst();
    }

    /** Явное «да» пользователя: REQUESTED -> GRANTED, user_message_id — доказательство. */
    public boolean grant(UUID confirmationId, long userMessageId) {
        return jdbc.update("UPDATE payment_confirmation SET state = 'GRANTED'::confirmation_state, "
                        + "resolved_at = now(), resolved_by = 'user:yes', user_message_id = ? "
                        + "WHERE id = ? AND state = 'REQUESTED'::confirmation_state",
                userMessageId, confirmationId) == 1;
    }

    /** Явное «нет»: REQUESTED -> DENIED. */
    public boolean deny(UUID confirmationId, long userMessageId) {
        return jdbc.update("UPDATE payment_confirmation SET state = 'DENIED'::confirmation_state, "
                        + "resolved_at = now(), resolved_by = 'user:no', user_message_id = ? "
                        + "WHERE id = ? AND state = 'REQUESTED'::confirmation_state",
                userMessageId, confirmationId) == 1;
    }

    /** payment_id пишется ТОЛЬКО в GRANTED-строку (§5.2, инвариант 1). */
    public void recordPaymentResult(UUID confirmationId, String paymentId) {
        jdbc.update("UPDATE payment_confirmation SET payment_id = ? "
                        + "WHERE id = ? AND state = 'GRANTED'::confirmation_state",
                paymentId, confirmationId);
    }

    /** payment_id исполненного платежа (для идемпотентности повторного confirm). */
    public Optional<String> findPaymentId(UUID draftId) {
        return jdbc.query(
                "SELECT payment_id FROM payment_confirmation "
                        + "WHERE draft_id = ? AND state = 'GRANTED'::confirmation_state",
                (rs, n) -> rs.getString("payment_id"), draftId).stream().findFirst();
    }

    /**
     * ADR-6: REQUESTED старше cutoff -> SILENT_TIMEOUT, драфт -> CANCELLED,
     * сессия -> CANCELLED (ожидание закрыто). @return число закранных подтверждений.
     */
    public int sweepSilentTimeouts(java.time.Instant cutoff) {
        record Pending(UUID id, UUID draftId) {
        }
        List<Pending> pending = jdbc.query(
                "SELECT id, draft_id FROM payment_confirmation "
                        + "WHERE state = 'REQUESTED'::confirmation_state AND requested_at < ?",
                (rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getObject("draft_id", UUID.class)),
                java.sql.Timestamp.from(cutoff));
        for (Pending p : pending) {
            jdbc.update("UPDATE payment_confirmation SET state = 'SILENT_TIMEOUT'::confirmation_state, "
                    + "resolved_at = now(), resolved_by = 'silent_timeout' WHERE id = ? AND state = 'REQUESTED'::confirmation_state", p.id());
            jdbc.update("UPDATE payment_draft SET status = 'CANCELLED'::draft_status, updated_at = now() "
                    + "WHERE id = ? AND status IN ('DRAFT'::draft_status, 'AWAITING_CONFIRMATION'::draft_status)", p.draftId());
            jdbc.update("UPDATE chat_session SET state = 'CANCELLED'::session_state, pending_question = NULL, "
                    + "pending_step = NULL, updated_at = now() "
                    + "WHERE id = (SELECT session_id FROM payment_draft WHERE id = ?) "
                    + "AND state = 'AWAITING_CONFIRMATION'::session_state", p.draftId());
        }
        return pending.size();
    }
}
