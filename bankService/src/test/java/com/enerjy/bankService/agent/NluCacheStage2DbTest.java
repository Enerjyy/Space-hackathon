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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 5, Stage 2 (CACHE_PLAN §3 шаги 4–5): fuzzy-кандидаты (trigram) и
 * детерминированная валидация слотов по user_entities.
 *
 * Проверяем (тесты написаны, НЕ запускались — по границе задачи):
 *  1) перефразированная фраза -> hit без LLM (fuzzy + валидация слотов);
 *  2) смена контрагента -> мимо кэша (детерминированный miss -> полный разбор);
 *  3) валидатор отключён (validator=null) — детерминированная часть работает сама.
 *
 * Схема — настоящий Flyway (V1 + V2 + V3) на embedded PostgreSQL 16.
 */
class NluCacheStage2DbTest extends EmbeddedPostgresBase {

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
        // Чистим кэш-таблицы между тестами (embedded PG общий на класс).
        jdbc.update("DELETE FROM nlu_cache_user");
        jdbc.update("DELETE FROM nlu_cache_global");
        jdbc.update("DELETE FROM user_entities");
        bank = new MockBankAdapter(new MockProperties(), trace, new Contracts(
                Path.of("..", "contracts").toAbsolutePath().normalize().toString()));

        llm = new CountingLlm();
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);

        NluCacheProperties cacheProps = new NluCacheProperties();
        cacheProps.setEnabled(true);
        cacheProps.setUserTtl(Duration.ofHours(1));
        cacheProps.setModelVersion("test-model");
        cacheProps.setSimilarityThreshold(0.1);
        cacheProps.setTopK(3);
        cache = new NluCache(jdbc, cacheProps, 0.6);

        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));

        // Валидатор не подключаем (null) — проверяем именно детерминированную часть (шаги 4–5).
        orchestrator = new AgentOrchestrator(bank, trace, sessions, payments, retry,
                nlu, llm, new PromptTemplates(), cache);
    }

    // ============ 1) перефразированная фраза -> hit без LLM ============

    @Test
    void rephrasedPhraseHitsCacheWithoutLlm() {
        llm.json = "{\"intent\":\"CREATE_PAYMENT\",\"confidence\":0.9,"
                + "\"slots\":{\"amountMinor\":\"120000\",\"recipientUnp\":\"193000003\","
                + "\"recipientName\":\"ООО «Поставщик-Синт»\",\"purpose\":\"Оплата по счёту\"}}";
        String user = "stage2-rephrase-" + UUID.randomUUID();

        // Первый разбор — полный (запись в кэш пользователя + user_entities).
        orchestrator.handleText("telegram", user, "заплати 193000003 1200 рублей за поставку");
        assertEquals(1, llm.jsonCalls, "первый разбор — полный (1 вызов LLM)");

        // Перефразированная фраза с тем же контрагентом -> fuzzy + валидация слотов -> hit.
        String rephrase = "переведи 1200 рублей на унп 193000003 за поставку";
        orchestrator.handleText("telegram", user, rephrase);
        assertEquals(1, llm.jsonCalls,
                "перефразированная фраза -> hit без LLM (fuzzy-кандидат + валидация слотов)");

        // user_entities содержит контрагента пользователя.
        Integer entities = jdbc.queryForObject(
                "SELECT count(*) FROM user_entities WHERE user_key = ? AND canonical_value = '193000003'",
                Integer.class, user);
        assertTrue(entities != null && entities >= 1, "контрагент зарегистрирован в user_entities");
    }

    // ============ 2) смена контрагента -> мимо кэша ============

    @Test
    void changedCounterpartyMissesCache() {
        llm.json = "{\"intent\":\"CREATE_PAYMENT\",\"confidence\":0.9,"
                + "\"slots\":{\"amountMinor\":\"120000\",\"recipientUnp\":\"193000003\","
                + "\"recipientName\":\"ООО «Поставщик-Синт»\",\"purpose\":\"Оплата по счёту\"}}";
        String user = "stage2-change-" + UUID.randomUUID();

        orchestrator.handleText("telegram", user, "заплати 193000003 1200 рублей за поставку");
        assertEquals(1, llm.jsonCalls);

        // Другой контрагент -> кандидат по смыслу близок, но слот recipientUnp не совпадает -> miss.
        orchestrator.handleText("telegram", user, "заплати 194000004 1200 рублей за поставку");
        assertEquals(2, llm.jsonCalls,
                "смена контрагента -> детерминированный miss -> полный разбор (2 вызова LLM)");

        // Исходный контрагент остаётся зарегистрированным в user_entities.
        Integer entities = jdbc.queryForObject(
                "SELECT count(*) FROM user_entities WHERE user_key = ? AND canonical_value = '193000003'",
                Integer.class, user);
        assertTrue(entities != null && entities >= 1);
    }

    // ============ 3) смена контрагента при валидации: несуществующий -> miss ============

    @Test
    void unknownCounterpartyDoesNotValidate() {
        // Кандидат с контрагентом, которого нет в user_entities -> validateSlots = false.
        NluCache.Candidate candidate = new NluCache.Candidate(
                Intent.CREATE_PAYMENT,
                java.util.Map.of("recipientUnp", "199999999"),
                "user", 0.9, "somecompact");
        String user = "stage2-unknown-" + UUID.randomUUID();
        boolean valid = cache.validateSlots(user, candidate, "заплати199999999");
        assertEquals(false, valid, "неизвестный контрагент не проходит детерминированную валидацию");
    }

    // ============ 4) идемпотентность кэша: повторный разбор не плодит дубли ============

    @Test
    void repeatedFullParseUpdatesInsteadOfDuplicating() {
        // Пишем один и тот же текст дважды НАПРЯМУЮ (минуя чтение кэша) — upsert должен
        // обновить запись, а не создать дубль (UNIQUE (user_key, compact) + ON CONFLICT).
        String user = "stage2-idem-" + UUID.randomUUID();
        String phrase = "заплати 193000003 1200 рублей за поставку";
        NluNormalizer.Norm norm = NluNormalizer.normalize(phrase);
        java.util.Map<String, String> slots = java.util.Map.of(
                "amountMinor", "120000", "recipientUnp", "193000003",
                "recipientName", "ООО «Поставщик-Синт»", "purpose", "Оплата по счёту");
        IntentRequest request = new IntentRequest(Intent.CREATE_PAYMENT, slots, 0.9, phrase);

        cache.storeAfterParse(user, norm, request);
        cache.storeAfterParse(user, norm, request);

        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_user WHERE user_key = ? AND compact = ?",
                Integer.class, user, norm.compact());
        assertEquals(1, rows, "повторный полный разбор обновляет запись, а не плодит дубли");

        // Глобальный кэш не затронут (фраза со слотами).
        Integer global = jdbc.queryForObject(
                "SELECT count(*) FROM nlu_cache_global WHERE compact = ?",
                Integer.class, norm.compact());
        assertEquals(0, global);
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