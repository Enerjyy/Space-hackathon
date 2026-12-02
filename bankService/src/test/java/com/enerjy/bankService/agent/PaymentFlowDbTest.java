package com.enerjy.bankService.agent;

import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.MockBankAdapter;
import com.enerjy.bankService.bank.MockProperties;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 2: детерминированная логика агента на настоящей PostgreSQL 16 (embedded),
 * схема — настоящий Flyway (V1 + V2). Intent'ы подаются hard-coded (Wave 3 — модель).
 *
 * Критерии готовности §7: полный цикл; «нет» — платёж не ушёл; молчание -> таймер ->
 * отменено; 500 -> 1 retry -> отказ (FAILED_RETRYABLE -> FAILED_FATAL); empty ->
 * честный пустой ответ; идемпотентность — двойной confirm -> один платёж.
 */
class PaymentFlowDbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;

    private MockProperties mockProps;
    private MockBankAdapter bank;
    private SessionRepository sessions;
    private PaymentRepository payments;
    private AgentOrchestrator orchestrator;
    private ConfirmationProperties confirmationProps;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        mockProps = new MockProperties();
        var trace = new com.enerjy.bankService.trace.TraceService(jdbc);
        sessions = new SessionRepository(jdbc);
        payments = new PaymentRepository(jdbc);
        bank = new MockBankAdapter(mockProps, trace, new Contracts(
                Path.of("..", "contracts").toAbsolutePath().normalize().toString()));
        var retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));
        orchestrator = new AgentOrchestrator(bank, trace, sessions, payments, retry);
        confirmationProps = new ConfirmationProperties();
        confirmationProps.setTtl(Duration.ofSeconds(60));
    }

    // ---- helpers: hard-coded intents (Wave 2 — модель не подключена) ----

    private static IntentRequest intent(com.enerjy.bankService.agent.Intent intent,
                                        Map<String, String> slots) {
        String raw = intent.name() + (slots.isEmpty() ? "" : " " + slots);
        return new IntentRequest(intent, slots, 1.0, raw);
    }

    private static Map<String, String> searchSlots() {
        return Map.of("dateFrom", "2026-06-01T00:00:00Z", "dateTo", "2026-12-31T00:00:00Z");
    }

    private static Map<String, String> paymentSlots() {
        return Map.of("amountMinor", "120000", "currency", "BYN",
                "recipientUnp", "193000003", "recipientName", "ООО «Поставщик-Синт»",
                "purpose", "Оплата по счёту SYN-2026-114");
    }

    private UUID sessionId(String chat) {
        return jdbc.queryForObject("SELECT id FROM chat_session WHERE external_chat_id = ?",
                UUID.class, chat);
    }

    private SessionState state(String chat) {
        return sessions.find(sessionId(chat)).orElseThrow().state();
    }

    private UUID draftId(String chat) {
        return jdbc.queryForObject(
                "SELECT id FROM payment_draft WHERE session_id = ? ORDER BY created_at DESC LIMIT 1",
                UUID.class, sessionId(chat));
    }

    private String draftStatus(String chat) {
        return jdbc.queryForObject("SELECT status::text FROM payment_draft WHERE id = ?",
                String.class, draftId(chat));
    }

    private String confirmationState(String chat) {
        return jdbc.queryForObject(
                "SELECT c.state::text FROM payment_confirmation c "
                        + "JOIN payment_draft d ON d.id = c.draft_id WHERE d.id = ? "
                        + "ORDER BY c.requested_at DESC LIMIT 1",
                String.class, draftId(chat));
    }

    private long countApiCalls(String chat, String operation) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_api_call a "
                        + "JOIN trace_step s ON s.id = a.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND a.operation = ?",
                Long.class, chat, operation);
        return n == null ? 0 : n;
    }

    private List<String> stepStatuses(String chat) {
        return jdbc.queryForList(
                "SELECT status::text FROM trace_step WHERE session_id = ? ORDER BY seq, id",
                String.class, sessionId(chat));
    }

    // ==================== критерий 1: полный цикл ====================

    @Test
    void fullCycleSearchThenDraftThenYesThenExecuted() {
        String chat = "wave2-full-" + UUID.randomUUID();

        // 1. Поиск
        String searchReply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.SEARCH_TXNS, searchSlots()));
        assertTrue(searchReply.contains("Нашёл"), searchReply);
        assertEquals(SessionState.SEARCH_PRESENTED, state(chat));

        // 2. Драфт
        orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        assertEquals(SessionState.AWAITING_CONFIRMATION, state(chat));
        assertEquals("AWAITING_CONFIRMATION", draftStatus(chat));
        assertEquals("REQUESTED", confirmationState(chat));

        // 3. Явное «да»
        String confirmReply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        assertTrue(confirmReply.contains("исполнен"), confirmReply);
        assertEquals(SessionState.EXECUTED, state(chat));
        assertEquals("EXECUTED", draftStatus(chat));
        assertEquals("GRANTED", confirmationState(chat));

        // Инвариант 1 на уровне SQL: payment_id есть ТОЛЬКО при GRANTED
        assertEquals(0L, (Long) jdbc.queryForObject(
                "SELECT count(*) FROM payment_confirmation WHERE state <> 'GRANTED' AND payment_id IS NOT NULL",
                Long.class));
        assertEquals(0L, (Long) jdbc.queryForObject(
                "SELECT count(*) FROM payment_confirmation WHERE state = 'GRANTED' AND payment_id IS NULL",
                Long.class));
        String paymentId = jdbc.queryForObject(
                "SELECT payment_id FROM payment_confirmation WHERE draft_id = ? AND state = 'GRANTED'",
                String.class, draftId(chat));
        assertNotNull(paymentId);

        // Каждый шаг протрассирован, факты с источником API_FACT
        assertTrue(countApiCalls(chat, "transactions.search") > 0);
        assertTrue(countApiCalls(chat, "payments.draft-confirm") > 0);
        Long evidenceRows = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.source = 'API_FACT'",
                Long.class, chat);
        assertTrue(evidenceRows > 0, "Факты из мока помечены API_FACT");
        // accountId без слота — явное допущение
        Long assumptions = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "WHERE s.session_id = ? AND e.source = 'ASSUMPTION'",
                Long.class, sessionId(chat));
        assertTrue(assumptions > 0, "Дефолт accountId записан как ASSUMPTION");
    }

    // ==================== критерий 2: «нет» — платёж не ушёл ====================

    @Test
    void noMeansNoPaymentAndDraftCancelled() {
        String chat = "wave2-no-" + UUID.randomUUID();
        orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        String reply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "нет")));

        assertTrue(reply.contains("Отменил"), reply);
        assertEquals(SessionState.CANCELLED, state(chat));
        assertEquals("CANCELLED", draftStatus(chat));
        assertEquals("DENIED", confirmationState(chat));

        // SQL-проверка: нет ни одного GRANTED, payment_id нигде
        Long granted = jdbc.queryForObject(
                "SELECT count(*) FROM payment_confirmation c "
                        + "JOIN payment_draft d ON d.id = c.draft_id "
                        + "JOIN chat_session s ON s.id = d.session_id "
                        + "WHERE s.external_chat_id = ? AND c.state = 'GRANTED'",
                Long.class, chat);
        assertEquals(0L, granted);
        Long withPaymentId = jdbc.queryForObject(
                "SELECT count(*) FROM payment_confirmation c "
                        + "JOIN payment_draft d ON d.id = c.draft_id "
                        + "JOIN chat_session s ON s.id = d.session_id "
                        + "WHERE s.external_chat_id = ? AND c.payment_id IS NOT NULL",
                Long.class, chat);
        assertEquals(0L, withPaymentId);
        // Исполнения не было вовсе: ни одного вызова draft-confirm
        assertEquals(0L, countApiCalls(chat, "payments.draft-confirm"));
    }

    // ==================== критерий 3: молчание -> таймер -> отменено ====================

    @Test
    void silenceThenTtlJobCancelsConfirmation() {
        String chat = "wave2-silence-" + UUID.randomUUID();
        orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        assertEquals("REQUESTED", confirmationState(chat));

        // Состарим подтверждение сильнее TTL (60 c)
        jdbc.update("UPDATE payment_confirmation SET requested_at = requested_at - interval '2 minutes' "
                + "WHERE draft_id = ?", draftId(chat));

        var job = new ConfirmationSweepJob(payments, new DocumentRepository(jdbc), new SearchOfferRepository(jdbc), confirmationProps);
        assertEquals(1, job.sweepExpiredConfirmations());

        assertEquals("SILENT_TIMEOUT", confirmationState(chat));
        assertEquals("CANCELLED", draftStatus(chat));
        assertEquals(SessionState.CANCELLED, state(chat));
        assertEquals(0L, countApiCalls(chat, "payments.draft-confirm"));

        // Свежее подтверждение не трогается
        String freshChat = "wave2-silence-fresh-" + UUID.randomUUID();
        orchestrator.handle("web", freshChat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        assertEquals(0, job.sweepExpiredConfirmations());
        assertEquals("REQUESTED", confirmationState(freshChat));

        // Позднее «да» после таймаута не исполняет платёж (инвариант 1)
        String lateReply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        assertTrue(lateReply.contains("не отправля") || lateReply.contains("закрыто"), lateReply);
        assertEquals("CANCELLED", draftStatus(chat));
    }

    // ==================== критерий 4: 500 -> 1 retry -> отказ ====================

    @Test
    void upstreamErrorRetriesOnceThenPoliteRefusalWithRecovery() {
        String chat = "wave2-500-" + UUID.randomUUID();
        mockProps.getOperations().put("draft-confirm", MockProperties.Mode.ERROR500);

        orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        String reply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));

        assertTrue(reply.contains("НЕ отправлен"), reply);
        assertFalse(reply.contains("исполнен"));
        // Два вызова: сбой и ретрай
        assertEquals(2L, countApiCalls(chat, "payments.draft-confirm"));
        // FAILED_RETRYABLE -> FAILED_FATAL в трейсе
        List<String> statuses = stepStatuses(chat);
        int failedRetryable = statuses.indexOf("FAILED_RETRYABLE");
        int failedFatal = statuses.lastIndexOf("FAILED_FATAL");
        assertTrue(failedRetryable >= 0, statuses.toString());
        assertTrue(failedFatal > failedRetryable, statuses.toString());
        // Платёж не ушёл: payment_id нет, «да» сохранено
        assertNull(jdbc.queryForObject(
                "SELECT payment_id FROM payment_confirmation WHERE draft_id = ? ORDER BY requested_at DESC LIMIT 1",
                String.class, draftId(chat)));
        assertEquals("GRANTED", confirmationState(chat));
        assertEquals("CONFIRMED", draftStatus(chat));

        // Восстановление: «банк» ожил — то же «да» исполняет платёж тем же ключом
        mockProps.getOperations().clear();
        String recovery = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        assertTrue(recovery.contains("исполнен"), recovery);
        assertEquals("EXECUTED", draftStatus(chat));
        assertNotNull(jdbc.queryForObject(
                "SELECT payment_id FROM payment_confirmation WHERE draft_id = ? AND state = 'GRANTED'",
                String.class, draftId(chat)));
    }

    // ==================== критерий 5: empty — честный пустой ответ ====================

    @Test
    void emptyModeGivesHonestEmptyAnswerWithSuggestion() {
        String chat = "wave2-empty-" + UUID.randomUUID();
        mockProps.setMode(MockProperties.Mode.EMPTY);

        String reply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.SEARCH_TXNS, searchSlots()));
        assertTrue(reply.contains("ничего не найдено"), reply);
        assertTrue(reply.contains("уточн"), reply);
        assertEquals(SessionState.AWAITING_INTENT, state(chat));
        assertEquals("EMPTY", stepStatuses(chat).stream()
                .filter("EMPTY"::equals).findFirst().orElse(null));
        // Никаких выдуманных данных: шаг помечен EMPTY, данных нет
        assertEquals(0L, countApiCalls(chat, "payments.draft-confirm"));
    }

    // ==================== критерий 6: идемпотентность ====================

    @Test
    void doubleConfirmProducesSinglePayment() {
        String chat = "wave2-idem-" + UUID.randomUUID();
        orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CREATE_PAYMENT, paymentSlots()));
        String firstReply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        String secondReply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));

        var paymentIdMatcher = java.util.regex.Pattern.compile("PAY-[0-9]{4}-[A-F0-9]{8}")
                .matcher(firstReply);
        assertTrue(paymentIdMatcher.find(), firstReply);
        String paymentId = paymentIdMatcher.group();
        assertTrue(secondReply.contains(paymentId),
                "Повторный confirm вернул тот же paymentId: " + secondReply);

        // Один вызов к «банку», один GRANTED, один платеж
        assertEquals(1L, countApiCalls(chat, "payments.draft-confirm"));
        Long granted = jdbc.queryForObject(
                "SELECT count(*) FROM payment_confirmation WHERE draft_id = ? AND state = 'GRANTED'",
                Long.class, draftId(chat));
        assertEquals(1L, granted);
        assertEquals("EXECUTED", draftStatus(chat));
    }

    // ==================== flaky: сбой -> ретрай -> успех ====================

    @Test
    void flakySearchRecoversOnRetryAndShowsResults() {
        String chat = "wave2-flaky-" + UUID.randomUUID();
        mockProps.getOperations().put("search", MockProperties.Mode.FLAKY);
        mockProps.setFlakyFailures(1);

        String reply = orchestrator.handle("web", chat, intent(
                com.enerjy.bankService.agent.Intent.SEARCH_TXNS, searchSlots()));
        assertTrue(reply.contains("Нашёл"), "После ретрая поиск успешен: " + reply);
        assertEquals(2L, countApiCalls(chat, "transactions.search"));
        List<String> statuses = stepStatuses(chat);
        assertTrue(statuses.contains("FAILED_RETRYABLE"), statuses.toString());
        assertTrue(statuses.contains("DONE"), statuses.toString());
        assertEquals(SessionState.SEARCH_PRESENTED, state(chat));
    }
}
