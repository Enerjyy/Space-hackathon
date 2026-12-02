package com.enerjy.bankService.agent;

import com.enerjy.bankService.bank.DraftStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Доступ к document_draft / document_confirmation (ADR-13).
 *
 * <p>Инвариант 1 гарантируется БД: {@code bank_document_id} пишется только в
 * строку с {@code state = GRANTED} (CHECK + partial unique index).</p>
 */
@Slf4j
@Service
public class DocumentRepository {

    private final JdbcTemplate jdbc;

    public DocumentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record DraftRow(UUID id, UUID sessionId, DraftStatus status, long clientId,
                           long bankDocumentId, String docNumber) {
    }

    public record ConfirmationRow(UUID id, UUID draftId, ConfirmationState state,
                                  Instant requestedAt, Long bankDocumentId) {
    }

    public UUID insertDraft(UUID sessionId, long clientId, long bankDocumentId,
                            String accountNumber, long amountMinor, String currency,
                            String counterpartyId, String counterpartyUnp, String counterpartyName,
                            String counterpartyAccount, String counterpartyBank, String counterpartyBic,
                            String purpose, String docNumber, java.time.LocalDate docDate,
                            UUID idempotencyKey, Instant expiresAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO document_draft (id, session_id, client_id, bank_document_id, status, "
                        + "account_number, amount_minor, currency, counterparty_id, counterparty_unp, "
                        + "counterparty_name, counterparty_account, counterparty_bank, counterparty_bic, "
                        + "purpose, doc_number, doc_date, idempotency_key, expires_at) "
                        + "VALUES (?, ?, ?, ?, 'AWAITING_CONFIRMATION'::draft_status, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?)",
                id, sessionId, clientId, bankDocumentId, accountNumber, amountMinor, currency,
                counterpartyId, counterpartyUnp, counterpartyName, counterpartyAccount,
                counterpartyBank, counterpartyBic, purpose, docNumber, docDate, idempotencyKey,
                java.sql.Timestamp.from(expiresAt));
        return id;
    }

    public Optional<DraftRow> findDraft(UUID draftId) {
        return jdbc.query("SELECT id, session_id, status, client_id, bank_document_id, doc_number "
                        + "FROM document_draft WHERE id = ?",
                (rs, n) -> new DraftRow(rs.getObject("id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        DraftStatus.valueOf(rs.getString("status")),
                        rs.getLong("client_id"), rs.getLong("bank_document_id"),
                        rs.getString("doc_number")),
                draftId).stream().findFirst();
    }

    public Optional<DraftRow> findLatestDraftBySession(UUID sessionId) {
        return jdbc.query("SELECT id, session_id, status, client_id, bank_document_id, doc_number "
                        + "FROM document_draft WHERE session_id = ? ORDER BY created_at DESC LIMIT 1",
                (rs, n) -> new DraftRow(rs.getObject("id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        DraftStatus.valueOf(rs.getString("status")),
                        rs.getLong("client_id"), rs.getLong("bank_document_id"),
                        rs.getString("doc_number")),
                sessionId).stream().findFirst();
    }

    public void updateStatus(UUID draftId, DraftStatus status) {
        jdbc.update("UPDATE document_draft SET status = ?::draft_status, updated_at = now() WHERE id = ?",
                status.name(), draftId);
    }

    public UUID insertConfirmation(UUID draftId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO document_confirmation (id, draft_id, state, requested_at) "
                + "VALUES (?, ?, 'REQUESTED'::confirmation_state, now())", id, draftId);
        return id;
    }

    public Optional<ConfirmationRow> findConfirmation(UUID confirmationId) {
        return jdbc.query("SELECT id, draft_id, state, requested_at, bank_document_id "
                        + "FROM document_confirmation WHERE id = ?",
                (rs, n) -> new ConfirmationRow(rs.getObject("id", UUID.class),
                        rs.getObject("draft_id", UUID.class),
                        ConfirmationState.valueOf(rs.getString("state")),
                        rs.getTimestamp("requested_at").toInstant(),
                        (Long) rs.getObject("bank_document_id")),
                confirmationId).stream().findFirst();
    }

    public Optional<ConfirmationRow> findLatestConfirmation(UUID draftId) {
        return jdbc.query("SELECT id, draft_id, state, requested_at, bank_document_id "
                        + "FROM document_confirmation WHERE draft_id = ? "
                        + "ORDER BY requested_at DESC LIMIT 1",
                (rs, n) -> new ConfirmationRow(rs.getObject("id", UUID.class),
                        rs.getObject("draft_id", UUID.class),
                        ConfirmationState.valueOf(rs.getString("state")),
                        rs.getTimestamp("requested_at").toInstant(),
                        (Long) rs.getObject("bank_document_id")),
                draftId).stream().findFirst();
    }

    public boolean grant(UUID confirmationId, long userMessageId) {
        return jdbc.update("UPDATE document_confirmation SET state = 'GRANTED'::confirmation_state, "
                        + "resolved_at = now(), resolved_by = 'user:yes', user_message_id = ? "
                        + "WHERE id = ? AND state = 'REQUESTED'::confirmation_state",
                userMessageId, confirmationId) == 1;
    }

    public boolean deny(UUID confirmationId, long userMessageId) {
        return jdbc.update("UPDATE document_confirmation SET state = 'DENIED'::confirmation_state, "
                        + "resolved_at = now(), resolved_by = 'user:no', user_message_id = ? "
                        + "WHERE id = ? AND state = 'REQUESTED'::confirmation_state",
                userMessageId, confirmationId) == 1;
    }

    /** Ид подписанного банком документа — только в GRANTED-строку. */
    public void recordBankDocumentId(UUID confirmationId, long bankDocumentId) {
        jdbc.update("UPDATE document_confirmation SET bank_document_id = ? "
                        + "WHERE id = ? AND state = 'GRANTED'::confirmation_state",
                bankDocumentId, confirmationId);
    }

    public Optional<Long> findBankDocumentId(UUID draftId) {
        return jdbc.query("SELECT bank_document_id FROM document_confirmation "
                        + "WHERE draft_id = ? AND state = 'GRANTED'::confirmation_state",
                (rs, n) -> (Long) rs.getObject(1), draftId).stream().findFirst();
    }

    /**
     * TTL молчания (ADR-6): REQUESTED старше cutoff → SILENT_TIMEOUT,
     * черновик → CANCELLED, сессия → CANCELLED. Подпись не вызывается.
     */
    public int sweepSilentTimeouts(Instant cutoff) {
        record Pending(UUID id, UUID draftId) {
        }
        List<Pending> pending = jdbc.query(
                "SELECT id, draft_id FROM document_confirmation "
                        + "WHERE state = 'REQUESTED'::confirmation_state AND requested_at < ?",
                (rs, n) -> new Pending(rs.getObject("id", UUID.class),
                        rs.getObject("draft_id", UUID.class)),
                java.sql.Timestamp.from(cutoff));
        for (Pending p : pending) {
            jdbc.update("UPDATE document_confirmation SET state = 'SILENT_TIMEOUT'::confirmation_state, "
                    + "resolved_at = now(), resolved_by = 'silent_timeout' "
                    + "WHERE id = ? AND state = 'REQUESTED'::confirmation_state", p.id());
            jdbc.update("UPDATE document_draft SET status = 'CANCELLED'::draft_status, updated_at = now() "
                    + "WHERE id = ? AND status IN ('DRAFT'::draft_status, "
                    + "'AWAITING_CONFIRMATION'::draft_status)", p.draftId());
            jdbc.update("UPDATE chat_session SET state = 'CANCELLED'::session_state, pending_question = NULL, "
                    + "pending_step = NULL, updated_at = now() "
                    + "WHERE id = (SELECT session_id FROM document_draft WHERE id = ?) "
                    + "AND state = 'AWAITING_CONFIRMATION'::session_state", p.draftId());
        }
        return pending.size();
    }
}
