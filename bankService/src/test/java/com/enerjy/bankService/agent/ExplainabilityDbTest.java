package com.enerjy.bankService.agent;

import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.trace.FactSource;
import com.enerjy.bankService.trace.TraceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 3: объяснимость. Ответ «почему?» собирается ИЗ trace_evidence
 * детерминированно; модель (здесь отключена) только перефразирует.
 * Проверяем: факты API/пользователя/допущения попадают в разбор
 * с источниками, придуманных фактов нет.
 */
class ExplainabilityDbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;
    private TraceService trace;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        trace = new TraceService(jdbc);
        sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id, state) "
                        + "VALUES (?, 'telegram', ?, 'IDLE')",
                sessionId, "explain-test-" + sessionId);
    }

    @Test
    void explanationIsBuiltFromTraceEvidence() {
        // Шаг 1: поиск — факт API + допущение по умолчанию
        long step1 = trace.startStep(sessionId, Intent.SEARCH_TXNS.name(), "transactions.search");
        try (var scope = trace.openStep(step1)) {
            trace.recordEvidence("search.totalElements", "42", FactSource.API_FACT, "api_call:x:1");
            trace.recordEvidence("accountId", "BY75SYNT00000000000000000001",
                    FactSource.ASSUMPTION, "rule:default");
        }
        trace.finishStep(step1, com.enerjy.bankService.trace.StepStatus.DONE);

        // Шаг 2: ввод пользователя
        long step2 = trace.startStep(sessionId, Intent.CREATE_PAYMENT.name(), "payment.create-draft");
        try (var scope = trace.openStep(step2)) {
            trace.recordEvidence("recipientUnp", "193000003", FactSource.USER_INPUT, "message:7");
        }
        trace.finishStep(step2, com.enerjy.bankService.trace.StepStatus.DONE);

        Explainer explainer = new Explainer(trace, null, null); // без модели
        String text = explainer.explain(sessionId);

        assertTrue(text.contains("API_FACT"), "факты «банка» должны быть помечены");
        assertTrue(text.contains("USER_INPUT"), "данные пользователя должны быть помечены");
        assertTrue(text.contains("ASSUMPTION"), "допущения должны быть помечены");
        assertTrue(text.contains("rule:default"), "применённые правила видны в разборе");
        assertTrue(text.contains("42"), "значение факта из трейса");
        assertTrue(text.contains("193000003"), "значение пользовательского ввода");
        assertTrue(text.contains("transactions.search"), "шаг с типом операции");
        // ничего не додумано: в разборе нет чужих значений
        assertTrue(!text.contains("999999999"));
    }

    @Test
    void emptyTraceGivesHonestEmptyExplanation() {
        Explainer explainer = new Explainer(trace, null, null);
        String text = explainer.explain(sessionId);
        assertTrue(text.contains("Разбор моих решений"));
        assertTrue(text.contains("Итого: фактов «банка» — 0"));
    }
}
