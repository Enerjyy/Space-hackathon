package com.enerjy.bankService.agent.search;

import com.enerjy.bankService.bank.api.BankApiDataset;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.testsupport.InMemoryBankApiAdapter;
import com.enerjy.bankService.testsupport.RecordingTraceSink;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 2 нечёткого поиска (ADR-17): {@link UniversalSearchService} на embedded PG —
 * банковский поиск (in-memory fake поверх того же BankApiDataset), локальный
 * ILIKE по payment_draft/document_draft, мерж с пометкой источника,
 * дедупликация и лимит выдачи.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UniversalSearchServiceDbTest extends EmbeddedPostgresBase {

    private static final long CLIENT = 2000000100L;
    private static final long DOC = 21000007L;

    private JdbcTemplate jdbc;
    private InMemoryBankApiAdapter bank;
    private UniversalSearchService search;

    @BeforeAll
    void setUp() {
        jdbc = jdbc();
        bank = new InMemoryBankApiAdapter(dataset(), new RecordingTraceSink());
        search = new UniversalSearchService(bank, new LocalSearchService(jdbc));
        seedDrafts();
    }

    private static BankApiDataset dataset() {
        return new BankApiDataset("../bank-api", true);
    }

    private void seedDrafts() {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id) "
                + "VALUES (?, 'web', ?)", sessionId, "search-test-" + sessionId);
        jdbc.update("INSERT INTO payment_draft (id, session_id, status, account_id, "
                        + "amount_minor, currency, recipient_unp, recipient_name, purpose, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), sessionId, "BY02BPSB30121000000000000000",
                15000L, "400000001", "ООО Ромашка 1",
                "Оплата за такси по договору", UUID.randomUUID());
        jdbc.update("INSERT INTO document_draft (id, session_id, client_id, bank_document_id, "
                        + "status, account_number, amount_minor, currency, counterparty_id, "
                        + "counterparty_unp, counterparty_name, counterparty_account, "
                        + "counterparty_bank, counterparty_bic, purpose, doc_number, doc_date, "
                        + "idempotency_key, expires_at) "
                        + "VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, 'BYN', ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "DATE '2026-11-25', ?, now() + interval '1 day')",
                UUID.randomUUID(), sessionId, CLIENT, DOC,
                "BY02BPSB30121000000000000000", 25000L, "CP-007",
                "400000001", "ООО Ромашка 1", "BY02BPSB30123000000000000000",
                "ОАО 'СБЕР БАНК' Г.МИНСК", "BPSBBY2X",
                "Оплата за такси по документу", "TR-2026-777", UUID.randomUUID());
    }

    // ==================== банковский поиск (BANK) ====================

    @Test
    void bankSearchCoversAllEntityTypes() {
        UniversalSearchService.SearchResult byCounterparty =
                search.search("ромашк");
        assertTrue(byCounterparty.bankOk());
        assertHasSource(byCounterparty.hits(), SearchSource.BANK);
        assertTrue(byCounterparty.hits().stream().anyMatch(h ->
                "COUNTERPARTY".equals(h.entityType())
                        && "ООО Ромашка 1".equals(h.title())), "контрагент");
        assertTrue(byCounterparty.hits().stream().anyMatch(h ->
                "DOCUMENT".equals(h.entityType()) && String.valueOf(DOC).equals(h.id())),
                "документ по контрагенту из атрибутов");

        UniversalSearchService.SearchResult byClient = search.search("вектор торг");
        assertTrue(byClient.hits().stream().anyMatch(h ->
                "CLIENT".equals(h.entityType()) && String.valueOf(CLIENT).equals(h.id())),
                "клиент по имени");

        UniversalSearchService.SearchResult byAccount =
                search.search("012100000000000000");
        assertTrue(byAccount.hits().stream().anyMatch(h ->
                "ACCOUNT".equals(h.entityType())
                        && h.id().startsWith("BY02BPSB30121000000000000000")),
                "счёт по части номера");
    }

    @Test
    void bankSearchNoMatchesAndBlankQuery() {
        assertTrue(search.search("зззнесуществующееслово").hits().isEmpty(),
                "ноль совпадений");
        assertTrue(search.search("   ").hits().isEmpty(), "пустой запрос — без вызова банка");
        assertTrue(search.search(null).hits().isEmpty());
    }

    // ==================== локальный поиск (LOCAL) ====================

    @Test
    void localDraftsFoundAndMarkedLocal() {
        UniversalSearchService.SearchResult result = search.search("такси");
        assertHasSource(result.hits(), SearchSource.LOCAL);
        assertTrue(result.hits().stream().anyMatch(h ->
                "PAYMENT_DRAFT".equals(h.entityType())
                        && "Оплата за такси по договору".equals(h.fields().get("purpose"))),
                "черновик платежа найден по назначению");
        assertTrue(result.hits().stream().anyMatch(h ->
                "DOCUMENT_DRAFT".equals(h.entityType())
                        && "TR-2026-777".equals(h.title())),
                "черновик документа найден по назначению");
        // банковские сущности по «такси» не находятся — только локальные
        assertTrue(result.hits().stream().allMatch(h -> h.source() == SearchSource.LOCAL));
    }

    @Test
    void localSearchByCounterpartyAndDocNumber() {
        // черновик документа ищется и по номеру, и по имени контрагента
        assertTrue(search.search("TR-2026").hits().stream().anyMatch(h ->
                "DOCUMENT_DRAFT".equals(h.entityType()) && "TR-2026-777".equals(h.title())));
        assertTrue(search.search("ООО Ромашка").hits().stream().anyMatch(h ->
                "PAYMENT_DRAFT".equals(h.entityType()) && h.source() == SearchSource.LOCAL));
    }

    // ==================== мерж, дедупликация, лимит ====================

    @Test
    void mergeHasBankAndLocalTogether() {
        UniversalSearchService.SearchResult result = search.search("ООО Ромашка 1");
        assertHasSource(result.hits(), SearchSource.BANK);
        assertHasSource(result.hits(), SearchSource.LOCAL);
        assertTrue(result.hits().stream().anyMatch(h ->
                "PAYMENT_DRAFT".equals(h.entityType())), "локальный черновик в мерже");
        assertTrue(result.hits().stream().anyMatch(h ->
                "COUNTERPARTY".equals(h.entityType())), "банковский контрагент в мерже");
    }

    @Test
    void duplicatesAreRemoved() {
        // счёт клиента есть и в mb_client_accounts, и в mb_balances — находка одна
        UniversalSearchService.SearchResult result =
                search.search("BY02BPSB30121000000000000000");
        long accountHits = result.hits().stream()
                .filter(h -> "ACCOUNT".equals(h.entityType())
                        && "BY02BPSB30121000000000000000".equals(h.id()))
                .count();
        assertEquals(1, accountHits, "дубликаты счета дедуплицированы");
    }

    @Test
    void limitIsRespected() {
        UniversalSearchService.SearchResult result = search.search("Оплата", 2);
        assertTrue(result.hits().size() <= 2, "лимит выдачи соблюдён");
        assertEquals(2, result.hits().size(), "совпадений больше лимита, поэтому ровно 2");
    }

    // ==================== сбой банка ====================

    @Test
    void bankFailureKeepsLocalHitsAndReportsError() {
        bank.failAlways(BankApiPort.OP_UNIVERSAL_SEARCH);
        try {
            UniversalSearchService.SearchResult result = search.search("ООО Ромашка 1");
            assertFalse(result.bankOk(), "ошибка банка сообщена наверх");
            assertNotNull(result.error());
            assertEquals(500, result.error().httpStatus());
            assertHasSource(result.hits(), SearchSource.LOCAL);
            assertFalse(result.hits().stream().anyMatch(h -> h.source() == SearchSource.BANK),
                    "банковских находок при сбое нет");
        } finally {
            bank.resetFailures();
        }
    }

    // ==================== helpers ====================

    private static void assertHasSource(List<SearchHit> hits, SearchSource source) {
        assertTrue(hits.stream().anyMatch(h -> h.source() == source),
                "есть находки источника " + source);
    }
}
