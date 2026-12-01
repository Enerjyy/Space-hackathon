package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.cache.CacheMetrics;
import com.enerjy.bankService.agent.cache.NluCache;
import com.enerjy.bankService.agent.cache.NluCacheProperties;
import com.enerjy.bankService.agent.cache.NluValidator;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.MockBankAdapter;
import com.enerjy.bankService.bank.MockProperties;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.trace.TraceService;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 5, Stage 3 (CACHE_PLAN §3 шаг 6): LLM-валидатор кэша.
 *
 * Проверяем (тесты написаны, НЕ запускались — по границе задачи):
 *  1) REUSE по перефразе -> выдаётся кэшированный IntentRequest (0 вызовов тяжёлой модели);
 *  2) UNSURE -> полный разбор (fallback безопасный);
 *  3) недоступность модели-валидатора -> полный разбор (fallback), ничего не ломается;
 *  4) промпт-валидатор НЕ содержит исполнения платежа (только сравнение смысла).
 *
 * Схема — настоящий Flyway (V1 + V2 + V3) на embedded PostgreSQL 16.
 */
class NluCacheStage3DbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;

    private MockBankAdapter bank;
    private TraceService trace;
    private SessionRepository sessions;
    private PaymentRepository payments;
    private NluCache cache;
    private AgentOrchestrator orchestrator;
    private ScriptedLlm llm;
    private CacheMetrics metrics;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        trace = new TraceService(jdbc);
        sessions = new SessionRepository(jdbc);
        payments = new PaymentRepository(jdbc);
        // Чистим кэш-таблицы между тестами (embedded PG общий на класс).
        jdbc.update("DELETE FROM nlu_cache_user");
        jdbc.update("DELETE FROM nlu_cache_global");
        jdbc.update("DELETE FROM user_entities");
        bank = new MockBankAdapter(new MockProperties(), trace, new Contracts(
                Path.of("..", "contracts").toAbsolutePath().normalize().toString()));

        llm = new ScriptedLlm();
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);

        NluCacheProperties cacheProps = new NluCacheProperties();
        cacheProps.setEnabled(true);
        cacheProps.setUserTtl(Duration.ofHours(1));
        cacheProps.setModelVersion("test-model");
        // Порог 0.0 — в тесте проверяем логику валидатора, а не тюнинг similarity.
        cacheProps.setSimilarityThreshold(0.0);
        cacheProps.setTopK(3);
        cacheProps.setValidatorEnabled(true);
        cache = new NluCache(jdbc, cacheProps, 0.6);

        NluValidator validator = new NluValidator(llm, new PromptTemplates());
        metrics = new CacheMetrics();

        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));

        orchestrator = new AgentOrchestrator(bank, trace, sessions, payments, retry,
                nlu, llm, new PromptTemplates(), cache, validator, metrics);
    }

    // ============ 1) REUSE по перефразе ============

    @Test
    void reuseOnParaphraseServesCachedRequest() {
        // Первый разбор (полный NLU) -> SEARCH_TXNS со слотом query (не сущность,
        // поэтому шаг 5 не перехватывает — работает именно шаг 6, LLM-валидатор).
        llm.nluJson = "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.9,"
                + "\"slots\":{\"query\":\"аренде\"}}";
        // Валидатор отвечает REUSE(0) — кандидат 0 совпадает по смыслу.
        llm.validatorJson = "{\"verdict\":\"REUSE\",\"index\":0}";
        String user = "stage3-reuse-" + UUID.randomUUID();

        orchestrator.handleText("telegram", user, "покажи транзакции по аренде за июль");
        assertEquals(1, llm.nluCalls, "первый разбор — полный NLU");

        // Перефразированная фраза: fuzzy-кандидат есть, детерминированная валидация
        // слотов (шаг 5) не срабатывает (нет слотов-сущностей) -> шаг 6, валидатор
        // REUSE -> выдача кэшированного IntentRequest.
        String rephrase = "выведи операции по аренде за июль";
        orchestrator.handleText("telegram", user, rephrase);
        assertEquals(1, llm.nluCalls,
                "REUSE по перефразе -> кэшированный IntentRequest, 0 вызовов тяжёлой NLU-модели");
        assertEquals(1, llm.validatorCalls, "валидатор вызван ровно один раз (шаг 6)");
        assertEquals(1, metrics.llmCallsSaved(), "llm_calls_saved инкрементирован на hit");
    }

    // ============ 2) UNSURE -> полный разбор ============

    @Test
    void unsureFallsBackToFullParse() {
        llm.nluJson = "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.9,\"slots\":{}}";
        llm.validatorJson = "{\"verdict\":\"UNSURE\",\"index\":-1}";
        String user = "stage3-unsure-" + UUID.randomUUID();

        orchestrator.handleText("telegram", user, "покажи транзакции за июль");
        assertEquals(1, llm.nluCalls);

        // Перефразированная фраза -> кандидат есть, но валидатор UNSURE -> полный разбор.
        orchestrator.handleText("telegram", user, "выведи операции за июль месяц");
        assertEquals(2, llm.nluCalls, "UNSURE -> полный NLU-разбор (2 вызова)");
        assertEquals(1, llm.validatorCalls);
        assertEquals(0, metrics.llmCallsSaved(), "UNSURE не экономит вызов LLM");
    }

    // ============ 3) недоступность валидатора -> полный разбор ============

    @Test
    void validatorUnavailableFallsBackSafely() {
        llm.nluJson = "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.9,\"slots\":{}}";
        llm.failValidator = true; // валидатор бросает LlmUnavailableException
        String user = "stage3-unavail-" + UUID.randomUUID();

        orchestrator.handleText("telegram", user, "покажи транзакции за август");
        assertEquals(1, llm.nluCalls);

        orchestrator.handleText("telegram", user, "выведи операции за август");
        assertEquals(2, llm.nluCalls,
                "модель-валидатор недоступна -> безопасный fallback: полный разбор");
        assertEquals(0, metrics.llmCallsSaved());
    }

    // ============ 4) промпт-валидатор не содержит исполнения платежа ============

    @Test
    void validatorPromptHasNoExecutionLogic() {
        String prompt = new PromptTemplates().cacheValidatorSystem().toLowerCase(java.util.Locale.ROOT);
        assertFalse(prompt.contains("создай платёж"), "промпт не должен содержать исполнения платежа");
        assertFalse(prompt.contains("подтверди платёж"), "промпт не должен содержать подтверждения");
        assertFalse(prompt.contains("вызови api"), "промпт не должен содержать вызова API");
        assertTrue(prompt.contains("сравниваешь смысл") || prompt.contains("смысл"),
                "промпт — только про сравнение смысла");
    }

    // ============ 5) валидатор: REUSE с невалидным индексом -> UNSURE ============

    @Test
    void reuseWithBadIndexIsUnsure() {
        NluValidator validator = new NluValidator(llm, new PromptTemplates());
        llm.validatorJson = "{\"verdict\":\"REUSE\",\"index\":5}";
        NluValidator.Verdict v = validator.validate("текст",
                List.of(new NluCache.Candidate(Intent.SEARCH_TXNS, Map.of(), "global", 0.9, "x")));
        assertFalse(v.isReuse(), "REUSE с индексом вне диапазона -> не REUSE (безопасно)");
    }

    /** Подменный LlmClient с раздельными ответами для NLU и валидатора. */
    private static final class ScriptedLlm implements LlmClient {
        String nluJson = "{}";
        String validatorJson = "{\"verdict\":\"UNSURE\",\"index\":-1}";
        boolean failValidator = false;
        int nluCalls = 0;
        int validatorCalls = 0;
        int textCalls = 0;

        @Override
        public String completeJson(String systemPrompt, String userPrompt) {
            if (systemPrompt.contains("валидатор смысла")) {
                validatorCalls++;
                if (failValidator) {
                    throw new LlmUnavailableException("валидатор недоступен (тест)");
                }
                return validatorJson;
            }
            nluCalls++;
            return nluJson;
        }

        @Override
        public String completeText(String systemPrompt, String userPrompt) {
            textCalls++;
            return "ok";
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public String label() {
            return "fake";
        }
    }
}