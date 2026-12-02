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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 4 (ADR-17): E2E-сценарии нечёткого поиска поверх того же стека, что и
 * прод (embedded PG + in-memory банк + faked LlmClient): «найди платёж
 * белтрансу» → несколько совпадений → кнопки → выбор → ответ с FactSource;
 * 500 мока → ретрай → успех; 500 оба раза → ретрай → честный отказ (ровно
 * 1 повтор); выбор документа из кнопок → «статус документа» работает.
 * Единственное совпадение сразу / ноль честно / TTL молчания — покрыты
 * в {@link FindAnythingDbTest} (singleMatch…, zeroMatches…, expiredPick…,
 * sweepJob…), здесь не дублируются.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FindAnythingE2eTest extends EmbeddedPostgresBase {

    private static final long CLIENT = 2000000100L;

    private JdbcTemplate jdbc;
    private InMemoryBankApiAdapter bank;
    private TraceService trace;

    @BeforeAll
    void setUp() {
        jdbc = jdbc();
        trace = new TraceService(jdbc);
        bank = new InMemoryBankApiAdapter(dataset(), trace);
        seedBeltransDrafts();
    }

    private static BankApiDataset dataset() {
        return new BankApiDataset("../bank-api", true);
    }

    private void seedBeltransDrafts() {
        jdbc.update("DELETE FROM search_offer");
        jdbc.update("DELETE FROM payment_draft");
        jdbc.update("DELETE FROM document_draft");
        UUID seedSession = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id) "
                + "VALUES (?, 'web', ?) ON CONFLICT DO NOTHING", seedSession, "e2e-seed");
        // Два «белтрансовских» черновика платежа — запрос из ТЗ находит оба.
        jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, "
                        + "amount_minor, currency, recipient_unp, recipient_name, purpose, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), seedSession, "BY02BPSB30121000000000000000",
                120000L, "100000001", "ОАО «Белтрансгаз»",
                "Оплата по договору поставки газа", UUID.randomUUID());
        jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, "
                        + "amount_minor, currency, recipient_unp, recipient_name, purpose, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), seedSession, "BY02BPSB30121000000000000000",
                45000L, "100000002", "БелТранс Логистик",
                "Транспортные услуги за ноябрь", UUID.randomUUID());
    }

    // ==================== helpers ====================

    private AgentOrchestrator orchestrator(NluExtractor nlu, LlmClient llm) {
        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));
        ConfirmationProperties confirmationProps = new ConfirmationProperties();
        confirmationProps.setTtl(Duration.ofSeconds(60));
        return new AgentOrchestrator(null, bank, null, new com.enerjy.bankService.agent.DocumentRepository(jdbc),
                trace, new SessionRepository(jdbc), new com.enerjy.bankService.agent.PaymentRepository(jdbc),
                retry, nlu, llm, new PromptTemplates(), null, null, null,
                new UniversalSearchService(bank, new LocalSearchService(jdbc)),
                new SearchOfferRepository(jdbc), confirmationProps);
    }

    private String state(String chat) {
        return new SessionRepository(jdbc).find(sessionId(chat)).orElseThrow().state().name();
    }

    private UUID sessionId(String chat) {
        return jdbc.queryForObject("SELECT id FROM chat_session WHERE external_chat_id = ?",
                UUID.class, chat);
    }

    private long universalSearchCalls(String chat) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_api_call a "
                        + "JOIN trace_step s ON s.id = a.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND a.operation = ?",
                Long.class, chat, BankApiPort.OP_UNIVERSAL_SEARCH);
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

    /** Faked LlmClient: один constrained-JSON ответ NLU, текст-вызовы запрещены. */
    private static final class FakeLlm implements LlmClient {
        private final String json;
        int jsonCalls = 0;

        FakeLlm(String json) {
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

    // ==================== «найди платёж белтрансу»: полный путь ====================

    @Test
    void beltransQueryMultipleMatchesButtonsPickAnswerWithFactSources() {
        String chat = "e2e-beltrans-" + UUID.randomUUID();
        FakeLlm llm = new FakeLlm(
                "{\"intent\":\"FIND_ANYTHING\",\"confidence\":0.9,\"slots\":{"
                        + "\"searchQuery\":\"белтрансу\","
                        + "\"searchVariants\":[\"белтрансу\",\"белтранс\",\"белтрансгаз\"]}}");
        NluExtractor nlu = new NluExtractor(llm, new PromptTemplates(), 0.6);
        AgentOrchestrator orch = orchestrator(nlu, llm);

        // 1) неполный запрос → модель даёт варианты → поиск находит оба черновика
        AgentReply reply = orch.handleTextReply("web", chat, "найди платёж белтрансу");

        assertEquals(1, llm.jsonCalls, "ровно один constrained-JSON вызов NLU");
        assertTrue(reply.hasButtons(), "несколько совпадений → кнопки");
        assertEquals(2, reply.buttons().size());
        assertTrue(reply.text().contains("1.") && reply.text().contains("2."),
                "список нумерованный");
        assertEquals("AWAITING_CLARIFICATION", state(chat));

        // 2) выбор reply-кнопкой (label = название находки)
        String pickedLabel = reply.buttons().get(0).label();
        AgentReply answer = orch.handleTextReply("web", chat, pickedLabel);

        assertTrue(answer.text().contains("Черновик платежа"), "ответ по выбранной сущности");
        assertTrue(answer.text().contains(pickedLabel));
        assertTrue(answer.text().contains("статус «DRAFT»"));
        assertFalse(answer.hasButtons());
        assertEquals("AWAITING_INTENT", state(chat));

        // 3) FactSource-разметка: находки — API_FACT, выбор — USER_INPUT,
        //    варианты — LLM_INFERENCE, searchQuery — USER_INPUT (ADR-16)
        assertTrue(evidenceExists(chat, "search.hit", "API_FACT"));
        assertTrue(evidenceExists(chat, "search.picked", "USER_INPUT"));
        assertTrue(evidenceExists(chat, "slot.searchVariants", "LLM_INFERENCE"));
        assertTrue(evidenceExists(chat, "slot.searchQuery", "USER_INPUT"));
        assertTrue(universalSearchCalls(chat) >= 1, "поиск шёл через порт банка");
    }

    // ==================== 500 мока → ретрай → успех ====================

    @Test
    void mock500FirstCallRetrySucceedsWithRealAnswer() {
        String chat = "e2e-retry-ok-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        bank.failNext(BankApiPort.OP_UNIVERSAL_SEARCH, 1);
        try {
            AgentReply reply = orch.handleReply("web", chat,
                    new IntentRequest(Intent.FIND_ANYTHING, Map.of("searchQuery", "белтранс"),
                            0.9, "найди платёж белтрансу"));

            assertFalse(reply.text().contains("не ответил"),
                    "после удачного ретрая — ответ, а не отказ");
            assertTrue(reply.hasButtons(), "данные найдены на повторной попытке");
            assertEquals(2, universalSearchCalls(chat),
                    "ровно 1 повтор после 500 (политика ретраев — в оркестраторе)");
        } finally {
            bank.resetFailures();
        }
    }

    // ==================== 500 оба раза → ретрай → честный отказ ====================

    @Test
    void mock500BothAttemptsRetryThenHonestRefusal() {
        String chat = "e2e-retry-fail-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);
        bank.failAlways(BankApiPort.OP_UNIVERSAL_SEARCH);
        try {
            // запрос без локальных находок — иначе черновики отвечают и при сбое банка
            AgentReply reply = orch.handleReply("web", chat,
                    new IntentRequest(Intent.FIND_ANYTHING,
                            Map.of("searchQuery", "зззнесуществующееслово"),
                            0.9, "найди зззнесуществующееслово"));

            assertTrue(reply.text().contains("не ответил"), "честный отказ без выдумывания");
            assertTrue(reply.text().contains("повторной попытки"), "ретрай упомянут");
            assertFalse(reply.hasButtons());
            assertEquals(2, universalSearchCalls(chat),
                    "отказ только после 1 повтора — не раньше");
        } finally {
            bank.resetFailures();
        }
    }

    // ==================== выбор документа из кнопок → «статус документа» ====================

    @Test
    void documentPickedFromButtonsThenStatusQueryWorks() {
        String chat = "e2e-doc-status-" + UUID.randomUUID();
        AgentOrchestrator orch = orchestrator(null, null);

        // «ромашк» находит и контрагента, и банковские документы — несколько совпадений
        AgentReply offered = orch.handleReply("web", chat,
                new IntentRequest(Intent.FIND_ANYTHING, Map.of("searchQuery", "ромашк"),
                        0.9, "найди ромашку"));
        assertTrue(offered.hasButtons(), "несколько совпадений → кнопки");

        // среди кнопок есть банковский документ 21000007 (№ 24000007, Исполнен) —
        // label документа = его номер из полей находки (ADR-17)
        AgentReply pick = null;
        for (var b : offered.buttons()) {
            if ("24000007".equals(b.label())) {
                pick = orch.handlePickCallback("web", chat, b.payload());
                break;
            }
        }
        assertNotNull(pick, "банковский документ предложен кнопкой");
        assertTrue(pick.text().contains("Документ № 24000007"), pick.text());
        assertTrue(pick.text().contains("Исполнен"), "статус из полей находки");
        assertEquals("AWAITING_INTENT", state(chat));

        // после выбора сценарий жив: «статус документа» по номеру работает
        String status = orch.handle("web", chat,
                new IntentRequest(Intent.DOCUMENT_STATUS,
                        Map.of("clientId", String.valueOf(CLIENT), "docNumber", "24000007"),
                        0.9, "статус документа 24000007"));
        assertTrue(status.contains("24000007"), status);
        assertTrue(status.contains("Исполнен"), "статус из API, не выдуман");
    }
}
