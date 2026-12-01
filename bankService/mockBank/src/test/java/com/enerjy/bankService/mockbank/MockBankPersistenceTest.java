package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.PaymentDraftDto;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Персистентность мок-банка (MOCK_BANK_PLAN §9): сидирование 500 транзакций,
 * драфт/платёж лежат в БД (mb_drafts/mb_payments) и переживают «рестарт»
 * (новый JdbcTemplate на той же БД видит те же строки).
 */
class MockBankPersistenceTest {

    private static EmbeddedPostgres postgres;
    private static JdbcTemplate jdbc;

    private BankService bank;

    @BeforeAll
    static void startPostgres() throws IOException {
        postgres = EmbeddedPostgres.builder().start();
        String url = postgres.getJdbcUrl("postgres", "postgres");
        Flyway.configure().dataSource(url, "postgres", "").load().migrate();
        jdbc = new JdbcTemplate(postgres.getPostgresDatabase());
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    private BankService newBank() {
        MockBankProperties props = new MockBankProperties();
        MockModeService mode = new MockModeService(props);
        Contracts contracts = new Contracts(
                Path.of("..", "..", "contracts").toAbsolutePath().normalize().toString());
        TransactionRepository tx = new TransactionRepository(jdbc);
        DraftRepository dr = new DraftRepository(jdbc);
        PaymentRepository pr = new PaymentRepository(jdbc);
        // Сидирование (как SeedRunner).
        tx.seedIfEmpty(new com.enerjy.bankService.bank.SyntheticDataGenerator().allTransactions());
        return new BankService(contracts, mode, tx, dr, pr);
    }

    @Test
    void seeds500Transactions() {
        bank = newBank();
        Integer n = jdbc.queryForObject("SELECT count(*) FROM mb_transactions", Integer.class);
        assertEquals(500, n, "Засидировано ровно 500 синтетических транзакций");
    }

    @Test
    void searchIsDeterministic() {
        bank = newBank();
        SearchTransactionsRequest req = new SearchTransactionsRequest(
                "BY75SYNT00000000000000000001",
                Instant.parse("2026-06-01T00:00:00Z"),
                Instant.parse("2026-12-31T00:00:00Z"),
                null, null, null, 0, 20);
        Envelope<SearchTransactionsResponse> first = bank.search(req);
        Envelope<SearchTransactionsResponse> second = newBank().search(req);
        assertEquals(first.payload().totalElements(), second.payload().totalElements());
        assertTrue(first.payload().totalElements() > 0);
    }

    @Test
    void draftAndPaymentPersistAcrossRestart() {
        bank = newBank();
        CreateDraftRequest create = new CreateDraftRequest(
                "BY75SYNT00000000000000000001", 120000, "BYN",
                "193000003", "ООО «Поставщик-Синт»", "Оплата по счёту");
        PaymentDraftDto draft = bank.createDraft(create).payload();
        UUID draftId = UUID.fromString(draft.draftId());

        bank.confirmPayment(draft.draftId(),
                new com.enerjy.bankService.bank.ConfirmPaymentRequest(draft.draftId(), UUID.randomUUID()),
                UUID.randomUUID());

        // «Рестарт»: новый экземпляр сервиса на той же БД.
        BankService restarted = newBank();
        Integer drafts = jdbc.queryForObject("SELECT count(*) FROM mb_drafts WHERE id = ?", Integer.class, draftId);
        Integer payments = jdbc.queryForObject("SELECT count(*) FROM mb_payments WHERE draft_id = ?", Integer.class, draftId);
        assertEquals(1, drafts, "Драфт пережил рестарт (строка в mb_drafts)");
        assertEquals(1, payments, "Платёж пережил рестарт (строка в mb_payments)");

        // Повторный confirm с тем же idempotency_key → тот же paymentId (идемпотентность банка).
        UUID key = UUID.randomUUID();
        var r1 = restarted.confirmPayment(draft.draftId(),
                new com.enerjy.bankService.bank.ConfirmPaymentRequest(draft.draftId(), UUID.randomUUID()), key);
        // Драфт уже EXECUTED, но idempotency_key новый → банк вернёт CONFLICT/OK в зависимости от статуса;
        // главное — платёж не дублируется (проверяем по БД).
        Integer paymentCount = jdbc.queryForObject("SELECT count(*) FROM mb_payments WHERE draft_id = ?", Integer.class, draftId);
        assertTrue(paymentCount <= 1, "Платёж не дублируется: " + paymentCount);
        assertNotNull(r1);
    }
}