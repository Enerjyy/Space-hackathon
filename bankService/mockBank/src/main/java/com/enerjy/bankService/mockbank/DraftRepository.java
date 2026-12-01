package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.DraftStatus;
import com.enerjy.bankService.bank.PaymentDraftDto;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Хранилище драфтов mb_drafts (MOCK_BANK_PLAN §5). Переживает рестарт.
 */
@Repository
@RequiredArgsConstructor
public class DraftRepository {

    private final JdbcTemplate jdbc;

    /** Создать драфт. */
    public PaymentDraftDto insert(PaymentDraftDto draft, UUID sessionId) {
        jdbc.update(
                "INSERT INTO mb_drafts (id, session_id, status, account_id, amount_minor, currency, "
                        + "recipient_unp, recipient_name, purpose, idempotency_key, created_at, updated_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.fromString(draft.draftId()), sessionId, draft.status().name(),
                draft.accountId(), draft.amountMinor(), draft.currency(),
                draft.recipientUnp(), draft.recipientName(), draft.purpose(),
                draft.idempotencyKey(), Timestamp.from(draft.createdAt()),
                Timestamp.from(draft.createdAt()), Timestamp.from(draft.expiresAt()));
        return draft;
    }

    public Optional<Row> findById(UUID id) {
        List<Row> rows = jdbc.query(
                "SELECT id, status, account_id, amount_minor, currency, recipient_unp, recipient_name, "
                        + "purpose, idempotency_key, created_at, expires_at FROM mb_drafts WHERE id = ?",
                (rs, n) -> new Row(
                        rs.getObject("id", UUID.class),
                        DraftStatus.valueOf(rs.getString("status")),
                        rs.getString("account_id"),
                        rs.getLong("amount_minor"),
                        rs.getString("currency"),
                        rs.getString("recipient_unp"),
                        rs.getString("recipient_name"),
                        rs.getString("purpose"),
                        rs.getObject("idempotency_key", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant()),
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void updateStatus(UUID id, DraftStatus status) {
        jdbc.update("UPDATE mb_drafts SET status = ?, updated_at = now() WHERE id = ?",
                status.name(), id);
    }

    public void deleteAll() {
        jdbc.update("DELETE FROM mb_drafts");
    }

    /** Строка драфта. */
    public record Row(
            UUID id,
            DraftStatus status,
            String accountId,
            long amountMinor,
            String currency,
            String recipientUnp,
            String recipientName,
            String purpose,
            UUID idempotencyKey,
            Instant createdAt,
            Instant expiresAt) {
    }
}