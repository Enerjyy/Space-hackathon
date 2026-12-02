package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import com.enerjy.bankService.agent.search.LocalSearchService;
import com.enerjy.bankService.agent.search.UniversalSearchService;
import com.enerjy.bankService.bank.api.BankApiDataset;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.testsupport.InMemoryBankApiAdapter;
import com.enerjy.bankService.trace.TraceService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;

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
 * Этап 3 нечёткого поиска (ADR-17): интент FIND_ANYTHING в оркестраторе.
 * Варианты написания приходят от модели (faked LlmClient); поиск — этап 2
 * (банк через in-memory fake + локальные ILIKE по черновикам); несколько
 * совпадений → нумерованный список + кнопки + pending_step search.pick;
 * одно → ответ сразу (API_FACT, origin api_call:<op>:<id>); ноль → честное
 * «не нашёл»; фолбэк без модели — один прямой поиск; TTL выбора; кэш NLU.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FindAnythingDbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;
    private InMemoryBankApiAdapter bank;
    private TraceService trace;
    private SessionRepository sessions;
    private UniversalSearchService search;
    private SearchOfferRepository offers;

    @BeforeAll
    void setUp() {
        jdbc = jdbc();
        trace = new TraceService(jdbc);
        bank = new InMemoryBankApiAdapter(dataset(), trace);
        sessions = new SessionRepository(jdbc);
        search = new UniversalSearchService(bank, new LocalSearchService(jdbc));
        offers = new SearchOfferRepository(jdbc);
        seedDrafts();
    }

    private static BankApiDataset dataset() {
        return new BankApiDataset("../bank-api", true);
    }

    private AgentOrchestrator orchestrator(NluExtractor nlu, LlmClient llm) {
        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));
        ConfirmationProperties confirmationProps = new ConfirmationProperties();
        confirmationProps.setTtl(Duration.ofSeconds(60));
        return new AgentOrchestrator(null, bank, null, new DocumentRepository(jdbc), trace,
                sessions, new PaymentRepository(jdbc), retry, nlu, llm, new PromptTemplates(),
                null, null, null, search, offers, confirmationProps);
    }

    private void seedDrafts() {
        jdbc.update("DELETE FROM search_offer");
        jdbc.update("DELETE FROM payment_draft");
        jdbc.update("DELETE FROM document_draft");
        UUID seedSession = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id) "
                + "VALUES (?, 'web', ?) ON CONFLICT DO NOTHING", seedSession, "find-seed");
        jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, "
                        + "amount_minor, currency, recipient_unp, recipient_name, purpose, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), seedSession, "BY02BPSB30121000000000000000",
                15000L, "400000001", "ООО Ромашка 1",
                "Оплата за такси по договору", UUID.randomUUID());
        jdbc.update("INSERT INTO document_draft (id, session_id, client_id, bank_document_id, "
                        + "status, account_number, amount_minor, currency, counterparty_id, "
                        + "counterparty_unp, counterparty_name, counterparty_account, "
                        + "counterparty_bank, counterparty_bic, purpose, doc_number, doc_date, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "DATE '2026-11-25', ?, now() + interval '1 day')",
                UUID.randomUUID(), seedSession, 2000000100L, 21000007L,
                "BY02BPSB30121000000000000000", 25000L, "CP-007",
                "400000001", "ООО Ромашка 1", "BY02BPSB30123000000000000000",
                "ОАО 'СБЕР БАНК' Г.МИНСК", "BPSBBY2X",
                "Оплата за такси по документу", "TR-2026-777", UUID.randomUUID());
        // 9 однотипных черновиков для проверки лимита кнопок (ADR-17: 8 + «и ещё N»)
        for (int i = 1; i <= 9; i++) {
            jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, "
                            + "amount_minor, currency, recipient_unp, recipient_name, purpose, "
                            + "idempotency_key, expires_at) "
                            + "VALUES (?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, now() + interval '1 day')",
                    UUID.randomUUID(), seedSession, "BY02BPSB30121000000000000000",
                    1000L * i, "40000000" + i, "Кофейня " + i,
                    "Оплата за кофе номер " + i, UUID.randomUUID());
        }
    }

    // ==================== helpers ====================

    private static IntentRequest findAnything(String query, String variants) {
        Map<String, String> slots = new java.util.LinkedHashMap<>();
        if (query != null) {
            slots.put("searchQuery", query);
        }
        if (variants != null) {
            slots.put("searchVariants", variants);
        }
        String raw = query != null ? query : "найди";
        return new IntentRequest(Intent.FIND_ANYTHING, slots, 0.9, raw);
    }

    private UUID sessionId(String chat) {
        return jdbc.queryForObject("SELECT id FROM chat_session WHERE external_chat_id = ?",
                UUID.class, chat);
    }

    private String state(String chat) {
        return sessions.find(sessionId(chat)).orElseThrow().state().name();
    }

    private String pendingStep(String chat) {
        return sessions.find(sessionId(chat)).orElseThrow().pendingStep();
    }

    private long universalSearchCalls(String chat) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_api_call a "
                        + "JOIN trace_step s ON s.id = a.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND a.operation = ?",
                Long.class, chat, BankApiPort.OP_UNIVERSAL_SEARCH);
        if (Boolean.parseBoolean(System.getProperty("debugTrace", "false"))) {
            System.out.println("[debug] universalSearchCalls(" + chat + ")=" + n
                    + "; all ops=" + jdbc.queryForList(
                    "SELECT a.operation FROM trace_api_call a "
                            + "JOIN trace_step s ON s.id = a.step_id "
                            + "JOIN chat_session cs ON cs.id = s.session_id "
                            + "WHERE cs.external_chat_id = ?", String.class, chat)
                    + "; evidence=" + jdbc.queryForList(
                    "SELECT e.field || '=' || e.origin FROM trace_evidence e "
                            + "JOIN trace_step s ON s.id = e.step_id "
                            + "JOIN chat_session cs ON cs.id = s.session_id "
                            + "WHERE cs.external_chat_id = ?", String.class, chat));
        }
        return n == null ? 0 : n;
    }

    private boolean evidenceExists(String chat, String field, String source) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.field = ? AND e.source::text = ?",
                Long.class, chat, field, source);
        return n != null && n > 0;
    }

    // ==================== сценарий: несколько → кнопки → выбор ====================

    @Test
    void multipleMatchesPresentNumberedListWithButtonsAndPendingPick() {
        String chat = "find-multi-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        AgentReply reply = orch.handleReply("web", chat, findAnything("такси", null));

        assertTrue(reply.hasButtons(), "несколько совпадений — есть кнопки");
        assertEquals(2, reply.buttons().size());
        assertTrue(reply.text().contains("1."), "список нумерованный");
        assertTrue(reply.text().contains("2."));
        // label кнопки = название находки, payload — машинный адрес выбора
        assertEquals("search.pick:", reply.buttons().get(0).payload().substring(0, "search.pick:".length()));
        assertTrue(reply.buttons().get(0).payload().endsWith(":1"));
        assertEquals("search.pick:", reply.buttons().get(1).payload().substring(0, "search.pick:".length()));
        assertEquals("ООО Ромашка 1", reply.buttons().get(0).label(), "label = название находки");
        assertEquals("TR-2026-777", reply.buttons().get(1).label());

        assertEquals("AWAITING_CLARIFICATION", state(chat));
        String pending = pendingStep(chat);
        assertNotNull(pending);
        assertTrue(pending.startsWith("search.pick:"), "pending_step ждёт выбор");
        Integer batchRows = jdbc.queryForObject(
                "SELECT count(*) FROM search_offer WHERE batch_id = ?",
                Integer.class, UUID.fromString(pending.substring("search.pick:".length())));
        assertEquals(2, batchRows, "совпадения сохранены пакетом");
        assertTrue(evidenceExists(chat, "search.hit", "API_FACT"), "находки в trace_evidence");
    }

    @Test
    void hitEvidenceCarriesHonestOriginsForBankAndLocalSources() {
        String chat = "find-origins-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        // «ромашк» находит и банковские сущности (контрагент/документы мока), и локальные черновики
        orch.handleReply("web", chat, findAnything("ромашк", null));

        Long bankOrigin = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.field = 'search.hit' "
                        + "AND e.origin LIKE 'api_call:bankapi.search.universal:%'",
                Long.class, chat);
        assertTrue(bankOrigin != null && bankOrigin >= 1,
                "банковская находка — origin api_call:<op>:<id>");
        Long localOrigin = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.origin LIKE 'local:%'",
                Long.class, chat);
        assertTrue(localOrigin != null && localOrigin >= 1,
                "локальная находка — origin local:<type>:<id>");
    }

    @Test
    void pickByReplyLabelResumesScenarioWithChosenEntity() {
        String chat = "find-pick-label-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        AgentReply offered = orch.handleReply("web", chat, findAnything("такси", null));

        // reply-кнопка: текст = label кнопки (детерминированный bypass, без модели)
        AgentReply answer = orch.handleTextReply("web", chat, "ООО Ромашка 1");

        assertTrue(answer.text().contains("Черновик платежа"), "платёж → статус драфта");
        assertTrue(answer.text().contains("статус «DRAFT»"));
        assertTrue(answer.text().contains("ООО Ромашка 1"));
        assertFalse(answer.hasButtons());
        assertEquals("AWAITING_INTENT", state(chat));
        assertNull(pendingStep(chat), "выбор закрывает ожидание");
        assertTrue(evidenceExists(chat, "search.picked", "USER_INPUT"), "выбор в trace_evidence");
    }

    @Test
    void pickByNumberAndByCallbackPayloadBothWork() {
        // --- номер из нумерованного списка ---
        String chat = "find-pick-num-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        AgentReply offered = orch.handleReply("web", chat, findAnything("такси", null));
        AgentReply byNumber = orch.handleTextReply("web", chat, "2");
        assertTrue(byNumber.text().contains("Документ № TR-2026-777"), "документ → статус");
        assertTrue(byNumber.text().contains("статус «DRAFT»"));

        // --- callback-путь (/messages/callback) ---
        String chatCb = "find-pick-callback-" + UUID.randomUUID();
        AgentReply offeredCb = orch.handleReply("web", chatCb, findAnything("такси", null));
        String payload = offeredCb.buttons().get(1).payload();
        AgentReply byCallback = orch.handlePickCallback("web", chatCb, payload);
        assertTrue(byCallback.text().contains("TR-2026-777"),
                "callback ведёт к тому же ответу по выбранной сущности");
        assertEquals("AWAITING_INTENT", state(chatCb));
        assertTrue(evidenceExists(chatCb, "search.picked", "USER_INPUT"));
    }

    @Test
    void singleMatchAnsweredImmediatelyWithApiFactOrigin() {
        String chat = "find-single-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        AgentReply reply = orch.handleReply("web", chat, findAnything("TR-2026-777", null));

        assertFalse(reply.hasButtons(), "одно совпадение — без кнопок");
        assertTrue(reply.text().contains("Документ № TR-2026-777"));
        assertTrue(reply.text().contains("статус «DRAFT»"));
        assertEquals("AWAITING_INTENT", state(chat));
        // ровно одна находка и честный origin локального черновика
        Long hitCount = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.field = 'search.hit'",
                Long.class, chat);
        assertEquals(1, hitCount, "найден ровно один документ");
        Long withLocalOrigin = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.origin LIKE 'local:%'",
                Long.class, chat);
        assertEquals(1, withLocalOrigin, "локальная находка — origin local:<type>:<id>");
    }

    @Test
    void zeroMatchesGivesHonestNotFoundWithHints() {
        String chat = "find-zero-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        AgentReply reply = orch.handleReply("web", chat, findAnything("зззнесуществующееслово", null));

        assertFalse(reply.hasButtons());
        assertTrue(reply.text().contains("ничего не нашлось"), "честное «не нашёл»");
        assertTrue(reply.text().contains("Подсказки") || reply.text().contains("подсказки"),
                "есть подсказка уточнить");
        assertEquals("AWAITING_INTENT", state(chat));
    }

    // ==================== фолбэк без модели ====================

    @Test
    void fallbackWithoutModelMakesSingleDirectSearchOnRawText() {
        String chat = "find-fallback-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        // ни searchQuery, ни searchVariants — честный фолбэк: один прямой поиск по rawText
        AgentReply reply = orch.handleReply("web", chat,
                new IntentRequest(Intent.FIND_ANYTHING, Map.of(), 0.9, "такси"));

        assertTrue(reply.hasButtons(), "фолбэк всё равно ищет и находит черновики");
        assertEquals(1, universalSearchCalls(chat),
                "без вариантов — ровно один прямой поиск (без перебора вариантов)");
        assertTrue(reply.text().contains("ООО Ромашка 1"));
    }

    @Test
    void searchRunsPerVariantAndDeduplicates() {
        String chat = "find-variants-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        AgentReply reply = orch.handleReply("web", chat,
                findAnything("такси", "такси\nоплата за такси\nТАКСИ"));

        // варианты: «такси» + «оплата за такси» (ТАКСИ дедуплицируется без учёта регистра)
        assertEquals(2, universalSearchCalls(chat), "поиск по каждому уникальному варианту");
        assertTrue(reply.hasButtons());
        long draftHits = jdbc.queryForObject(
                "SELECT count(*) FROM search_offer o "
                        + "JOIN chat_session cs ON cs.id = o.session_id "
                        + "WHERE cs.external_chat_id = ?",
                Long.class, chat);
        assertEquals(2, draftHits, "совпадения дедуплицированы между вариантами");
    }

    // ==================== лимит кнопок (ADR-17) ====================

    @Test
    void moreThanEightMatchesShowEightButtonsAndOverflowNote() {
        String chat = "find-overflow-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        AgentReply reply = orch.handleReply("web", chat, findAnything("кофе", null));

        assertEquals(8, reply.buttons().size(), "лимит кнопок — 8");
        assertTrue(reply.text().contains("… и ещё 1"), "переполнение — «…и ещё N — уточните запрос»");
        assertTrue(reply.text().contains("уточните запрос"));
    }

    // ==================== TTL выбора (ADR-6/ADR-17) ====================

    @Test
    void expiredPickResetsSessionWithHonestMessage() {
        String chat = "find-ttl-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        AgentReply offered = orch.handleReply("web", chat, findAnything("такси", null));

        jdbc.update("UPDATE search_offer SET created_at = now() - interval '2 hours' "
                + "WHERE batch_id = ?", UUID.fromString(pendingStep(chat)
                .substring("search.pick:".length())));

        AgentReply answer = orch.handleTextReply("web", chat, "ООО Ромашка 1");
        assertTrue(answer.text().toLowerCase().contains("истек"),
                "честное сообщение о том, что выбор истёк");
        assertTrue(answer.text().contains("сброшена"), "сессия сброшена");
        assertEquals("AWAITING_INTENT", state(chat));
        assertNull(pendingStep(chat));
    }

    @Test
    void sweepJobClosesExpiredPicks() {
        String chat = "find-sweep-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        orch.handleReply("web", chat, findAnything("такси", null));
        jdbc.update("UPDATE search_offer SET created_at = now() - interval '2 hours' "
                + "WHERE batch_id = ?", UUID.fromString(pendingStep(chat)
                .substring("search.pick:".length())));

        ConfirmationProperties ttlProps = new ConfirmationProperties();
        ttlProps.setTtl(Duration.ofSeconds(60));
        new ConfirmationSweepJob(new PaymentRepository(jdbc), new DocumentRepository(jdbc),
                offers, ttlProps).sweepExpiredConfirmations();

        assertEquals("AWAITING_INTENT", state(chat), "TTL-джоба сбросила сессию");
        assertNull(pendingStep(chat));
    }

    // ==================== варианты от модели (faked LlmClient) ====================

    @Test
    void modelVariantsFlowThroughNluToSearchAndButtons() {
        String chat = "find-model-" + UUID.randomUUID();
        // Модель видит только текст пользователя (ADR-16) и выдаёт варианты написания.
        CountingLlm llm = new CountingLlm(
                "{\"intent\":\"FIND_ANYTHING\",\"confidence\":0.9,\"slots\":{"
                        + "\"searchQuery\":\"такси\","
                        + "\"searchVariants\":[\"такси\",\"оплата за такси\"]}}");
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);
        AgentOrchestrator orch = orchestrator(nlu, llm);

        AgentReply reply = orch.handleTextReply("web", chat, "найди платёж за такси");

        assertEquals(1, llm.jsonCalls, "один constrained-JSON вызов NLU");
        assertTrue(reply.hasButtons(), "варианты нашли черновики — предложен выбор");
        assertTrue(reply.text().contains("1."));
        // варианты — вывод модели, в трейсе помечены LLM_INFERENCE (не USER_INPUT)
        assertTrue(evidenceExists(chat, "slot.searchVariants", "LLM_INFERENCE"));
        assertTrue(evidenceExists(chat, "slot.searchQuery", "USER_INPUT"),
                "searchQuery — дословный фрагмент текста пользователя");
    }

    // ==================== сбой банка — честный отказ ====================

    @Test
    void bankErrorWithNoLocalHitsGivesHonestRefusal() {
        String chat = "find-error-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        bank.failAlways(BankApiPort.OP_UNIVERSAL_SEARCH);
        try {
            AgentReply reply = orch.handleReply("web", chat,
                    findAnything("зззнесуществующееслово", null));
            assertTrue(reply.text().contains("не ответил"), "честный отказ без выдумывания");
            assertFalse(reply.hasButtons());
        } finally {
            bank.resetFailures();
        }
    }

    // ==================== кэш NLU: варианты едут вместе с IntentRequest ====================

    @Test
    void variantsRideWithCachedIntentRequestAndTextChangedMisses() {
        com.enerjy.bankService.agent.cache.NluCacheProperties cacheProps =
                new com.enerjy.bankService.agent.cache.NluCacheProperties();
        cacheProps.setEnabled(true);
        cacheProps.setUserTtl(Duration.ofHours(1));
        cacheProps.setModelVersion("test-model");
        cacheProps.setSimilarityThreshold(0.1);
        cacheProps.setTopK(3);
        com.enerjy.bankService.agent.cache.NluCache cache =
                new com.enerjy.bankService.agent.cache.NluCache(jdbc, cacheProps, 0.6);

        String user = "find-cache-" + UUID.randomUUID();
        var norm = com.enerjy.bankService.agent.nlu.NluNormalizer.normalize("найди платёж за такси");
        Map<String, String> slots = Map.of(
                "searchQuery", "такси",
                "searchVariants", "такси\nоплата за такси");
        cache.storeAfterParse(user, norm,
                new IntentRequest(Intent.FIND_ANYTHING, slots, 0.9, "найди платёж за такси"));

        // 1) варианты едут вместе с кэшированным IntentRequest
        var cached = cache.lookupUser(user, norm.compact());
        assertTrue(cached.isPresent());
        assertEquals("FIND_ANYTHING", cached.get().intent().name());
        assertEquals("такси\nоплата за такси", cached.get().slots().get("searchVariants"),
                "варианты хранятся в кэше вместе со слотами");

        // 2) смена поискового текста → детерминированный miss (как в Stage 2)
        var candidate = new com.enerjy.bankService.agent.cache.NluCache.Candidate(
                Intent.FIND_ANYTHING, slots, "user", 0.9, norm.compact());
        assertFalse(cache.validateSlots(user, candidate,
                        com.enerjy.bankService.agent.nlu.NluNormalizer.normalize("найди платёж за жэку")
                                .compact()),
                "другой запрос — варианты переиспользовать нельзя");
        assertTrue(cache.validateSlots(user, candidate, norm.compact()),
                "тот же текст — кандидат валиден");
    }

    // ==================== NLU: разбор вариантов из вывода модели ====================

    @Test
    void nluJoinsVariantArrayIntoSingleSlotAndAcceptsFindAnything() {
        CountingLlm llm = new CountingLlm(
                "{\"intent\":\"FIND_ANYTHING\",\"confidence\":0.85,\"slots\":{"
                        + "\"searchQuery\":\"белтрансу\","
                        + "\"searchVariants\":[\"белтрансу\",\"белтранс\",\"платёж белтранс\"]}}");
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);
        IntentRequest request = nlu.extract("найди платёж белтрансу");
        assertEquals(Intent.FIND_ANYTHING, request.intent());
        assertEquals("белтрансу", request.slots().get("searchQuery"));
        assertEquals("белтрансу\nбелтранс\nплатёж белтранс",
                request.slots().get("searchVariants"),
                "массив из вывода модели склеивается в строковый слот (едет через кэш)");
    }

    // ==================== подмена LlmClient ====================

    /** Подменный LlmClient: считает вызовы и возвращает заданный JSON. */
    private static final class CountingLlm implements LlmClient {
        private final String json;
        int jsonCalls = 0;

        CountingLlm(String json) {
            this.json = json;
        }

        @Override
        public String completeJson(String systemPrompt, String userPrompt) {
            jsonCalls++;
            return json;
        }

        @Override
        public String completeText(String systemPrompt, String userPrompt) {
            throw new LlmUnavailableException("не используется в тесте");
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
