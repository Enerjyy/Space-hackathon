package com.enerjy.bankService.agent;

import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 3 (ADR-13): инвариант 1 на уровне БД для документов.
 * CHECK {@code chk_doc_bank_id_only_granted}: банковский id документа пишется
 * ТОЛЬКО в GRANTED-строку; partial unique index {@code ux_doc_conf_granted}:
 * на драфт максимум одна GRANTED. Негативный SQL-тест — сигнатура запрета.
 */
class DocumentConfirmationConstraintsDbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;

    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID DRAFT = UUID.fromString("00000000-0000-4000-8000-0000000000b2");

    @BeforeAll
    static void wire() {
        jdbc = jdbc();
        seed(jdbc);
    }

    @Test
    void bankDocumentIdIsAllowedOnlyInGrantedRow() {
        // GRANTED с bank_document_id — разрешено (это сам механизм onGranted).
        jdbc.update("INSERT INTO document_confirmation (id, draft_id, state, resolved_at, resolved_by, bank_document_id) "
                        + "VALUES (?, ?, 'GRANTED', ?, 'user:yes', 170123)",
                UUID.randomUUID(), DRAFT, Timestamp.from(Instant.now()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM document_confirmation WHERE state = 'GRANTED'", Integer.class),
                "GRANTED остаётся ровно одна");

        // НЕ-GRANTED строка с bank_document_id — запрещена CHECK-констрейнтом.
        var ex = assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("INSERT INTO document_confirmation (id, draft_id, state, bank_document_id) "
                                + "VALUES (?, ?, 'DENIED', 170124)",
                        UUID.randomUUID(), DRAFT));
        assertTrue(String.valueOf(ex.getMessage()).contains("chk_doc_bank_id_only_granted"),
                "нарушение именно CHECK-констрейнта: " + ex.getMessage());

        // Вторая GRANTED на тот же драфт — запрещена partial unique index.
        var dup = assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("INSERT INTO document_confirmation (id, draft_id, state, bank_document_id) "
                                + "VALUES (?, ?, 'GRANTED', 170125)",
                        UUID.randomUUID(), DRAFT));
        assertTrue(String.valueOf(dup.getMessage()).contains("ux_doc_conf_granted"),
                "нарушение именно partial unique index: " + dup.getMessage());
    }

    private static void seed(JdbcTemplate j) {
        j.update("INSERT INTO chat_session (id, channel, external_chat_id, state) "
                        + "VALUES (?, 'web', 'doc-check-1', 'IDLE') ON CONFLICT DO NOTHING",
                SESSION);
        j.update("INSERT INTO document_draft (id, session_id, client_id, bank_document_id, status, "
                        + "account_number, amount_minor, currency, counterparty_id, counterparty_unp, "
                        + "counterparty_name, counterparty_account, counterparty_bank, counterparty_bic, "
                        + "purpose, doc_number, doc_date, idempotency_key, expires_at) VALUES "
                        + "(?, ?, 2000000020, 900001, 'DRAFT', 'BY02BPSB30121962750139330010', 120000, "
                        + "'BYN', 'CP-001', '191000001', 'Контрагент-Синт', 'BY66BPSB30123456789012345678', "
                        + "'ОАО Банк', 'BPSBBY2X', 'Оплата по счёту', '0001', DATE '2026-12-01', "
                        + "?, now() + interval '1 day') ON CONFLICT DO NOTHING",
                DRAFT, SESSION, UUID.randomUUID());
    }
}
