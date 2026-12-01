package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.cache.NluCache;
import com.enerjy.bankService.agent.cache.NluCacheProperties;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import com.enerjy.bankService.agent.nlu.NluNormalizer;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Wave 5, Stage 1 (CACHE_PLAN §3–§4): точный NLU-кэш (шаги 1–3).
 *
 * Проверяем (тесты написаны, но НЕ запускались — по границе задачи):
 *  1) повторная фраза -> 0 вызовов LLM (берётся из кэша);
 *  2) кэш пользователя не работает между пользователями (strict scope);
 *  3) фраза подтверждения («да») не матчится кэшем (whitelist, инвариант 6);
 *  4) AMBIGUOUS / низкий confidence не кэшируется (инвариант 5).
 *
 * Схема — настоящий Flyway (V1 + V2 + V3) на embedded PostgreSQL 16.
 */
class NluCacheStage1DbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;

    private MockBankAdapter bank;
    private TraceService trace;
    private SessionRepository sessions;
    private PaymentRepository payments;
    private CountingLlm llm;
    private NluCache cache;
    private AgentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        trace = new TraceService(jdbc);
        sessions = new SessionRepository(jdbc);
        payments = new PaymentRepository(jdbc);
        bank = new MockBankAdapter(new MockProperties(), trace, new Contracts(
                Path.of("..", "contracts").toAbsolutePath().normalize().toString()));

        llm = new CountingLlm();
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);

        NluCacheProperties cacheProps = new NluCacheProperties();
        cacheProps.setEnabled(true);
        cacheProps.setUserTtl(Duration.ofHours(1));
        cacheProps.setModelVersion("test-model");
        cache = new NluCache(jdbc, cacheProps, 0.6);

        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));

        orchestrator = new AgentOrchestrator(bank, trace, sessions, payments, retry,
                nlu, llm, new PromptTemplates(), cache);
    }

    // ==================== 1) повторная фраза -> 0 вызовов LLM ====================

    @Test
    void repeatedPhraseIsServedFromCacheWithoutLlm() {
        llm.json = "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.9,\"slots\":{}}";
        String chat = "cache-repeat-" + UUID.randomUUID();
        String phrase = "Покажи транзакции за июль 2026";

        String first = orchestrator.handleText("telegram", chat, phrase);
        assertEquals(1, llm.jsonCalls, "первый разбор — полный (1 вызов LLM)");

        String second = orchestrator.handleText("telegram", chat, phrase);
        assertEquals(1, llm.jsonCalls, "повторная фраза -> 0 вызовов LLM (hit глобального кэша)");
        assertEquals(first, second, "ответ детерминирован и одинаков");

        String compact = NluNormalizer.normalize(phrase).compact();
        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_global WHERE compact = ?", Integer.class, compact);
        assertEquals(1, rows, "фраза без слотов записана в глобальный кэш");
    }

    // ==================== 2) кэш не работает между пользователями ====================

    @Test
    void userCacheIsScopedPerUser() {
        llm.json = "{\"intent\":\"CREATE_PAYMENT\",\"confidence\":0.9,"
                + "\"slots\":{\"amountMinor\":\"120000\",\"recipientUnp\":\"193000003\","
                + "\"recipientName\":\"ООО «Поставщик-Синт»\",\"purpose\":\"Оплата по счёту\"}}";
        String phrase = "Заплати 193000003 1200 рублей за поставку";
        String userA = "userA-" + UUID.randomUUID();
        String userB = "userB-" + UUID.randomUUID();

        orchestrator.handleText("telegram", userA, phrase);
        assertEquals(1, llm.jsonCalls);

        orchestrator.handleText("telegram", userB, phrase);
        assertEquals(2, llm.jsonCalls,
                "кэш пользователя строго по user_key: у другого пользователя — полный разбор");

        orchestrator.handleText("telegram", userA, phrase);
        assertEquals(2, llm.jsonCalls,
                "повтор того же пользователя — из его кэша (0 вызовов LLM)");

        String compact = NluNormalizer.normalize(phrase).compact();
        Integer global = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_global WHERE compact = ?", Integer.class, compact);
        assertEquals(0, global, "фраза со слотами не попадает в глобальный кэш");
    }

    // ==================== 3) подтверждение не матчится кэшем ====================

    @Test
    void confirmationPhraseNeverHitsCache() {
        llm.json = "{\"intent\":\"CONFIRM_PAYMENT\",\"confidence\":0.9,\"slots\":{\"answer\":\"да\"}}";
        String chat = "cache-confirm-" + UUID.randomUUID();

        orchestrator.handleText("telegram", chat, "да");
        orchestrator.handleText("telegram", chat, "да");

        assertEquals(2, llm.jsonCalls,
                "управляющая фраза подтверждения не проходит через кэш (whitelist раньше кэша)");

        Integer global = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_global WHERE compact = 'да'", Integer.class);
        Integer user = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_user WHERE compact = 'да'", Integer.class);
        assertEquals(0, global);
        assertEquals(0, user);
    }

    // ==================== 4) AMBIGUOUS не кэшируется ====================

    @Test
    void ambiguousResultIsNotCached() {
        // Низкая confidence -> NluExtractor вернёт AMBIGUOUS.
        llm.json = "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.2,\"slots\":{}}";
        String chat = "cache-amb-" + UUID.randomUUID();
        String phrase = "что-то совсем непонятное";

        orchestrator.handleText("telegram", chat, phrase);
        orchestrator.handleText("telegram", chat, phrase);

        assertEquals(2, llm.jsonCalls, "AMBIGUOUS не кэшируется: оба раза полный разбор");

        String compact = NluNormalizer.normalize(phrase).compact();
        Integer global = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_global WHERE compact = ?", Integer.class, compact);
        Integer user = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_user WHERE compact = ?", Integer.class, compact);
        assertEquals(0, global);
        assertEquals(0, user);
    }

    /** Подменный LlmClient: считает вызовы и возвращает заданный JSON. */
    private static final class CountingLlm implements LlmClient {
        String json = "{}";
        int jsonCalls = 0;
        int textCalls = 0;

        @Override
        public String completeJson(String systemPrompt, String userPrompt) {
            jsonCalls++;
            return json;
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