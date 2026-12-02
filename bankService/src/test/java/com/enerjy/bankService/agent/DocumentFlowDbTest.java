package com.enerjy.bankService.agent;

import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.BankApiDataset;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.bank.api.BankApiProperties;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.testsupport.InMemoryBankApiAdapter;
import com.enerjy.bankService.trace.TraceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 5D/5D+ (ADR-12/ADR-13/ADR-14): сквозные сценарии бота на СЛУЧАЙНЫХ
 * клиентах из ×10-набора — баланс, контрагенты, документы с фильтрами,
 * создание → «да» → Исполнен, «нет» → черновик, молчание → TTL → отмена,
 * 500 → ретрай → отказ. Плюс проверки БД: подпись только в истории с явным
 * «да», все шаги в trace_*.
 *
 * <p>Клиент выбирается детерминированным {@link Random} с фиксированным seed
 * из набора сгенерированных (id ≥ 2000000100), чтобы прогон был воспроизводим,
 * но не сводился к одному заранее прописанному клиенту.</p>
 */
class DocumentFlowDbTest extends EmbeddedPostgresBase {

    private static final long SEED = 0xD0C2026L;

    private static JdbcTemplate jdbc;

    private BankApiDataset dataset;
    private InMemoryBankApiAdapter bankApi;
    private BankApiProperties bankApiProps;
    private SessionRepository sessions;
    private PaymentRepository payments;
    private DocumentRepository documents;
    private TraceService trace;
    private AgentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        trace = new TraceService(jdbc);
        sessions = new SessionRepository(jdbc);
        payments = new PaymentRepository(jdbc);
        documents = new DocumentRepository(jdbc);
        dataset = new BankApiDataset(Path.of("..", "bank-api").toAbsolutePath().normalize().toString());
        bankApi = new InMemoryBankApiAdapter(dataset, trace);
        bankApiProps = new BankApiProperties();
        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));
        orchestrator = new AgentOrchestrator(null, bankApi, bankApiProps, documents, trace,
                sessions, payments, retry, null, null, null, null, null, null);
    }

    // ==================== выбор случайного клиента ====================

    private ClientDto randomClient() {
        return randomClient(0);
    }

    private ClientDto randomClient(int index) {
        List<ClientDto> candidates = dataset.allClients().stream()
                .filter(c -> c.id() >= 2000000100L)
                .filter(c -> c.accounts() != null && !c.accounts().isEmpty())
                .filter(c -> !dataset.counterparties(c.id()).isEmpty())
                .filter(c -> !dataset.documents(c.id()).isEmpty())
                .sorted(Comparator.comparingLong(ClientDto::id))
                .toList();
        assertFalse(candidates.isEmpty(), "в ×10-наборе есть подходящие клиенты");
        return candidates.get(new Random(SEED + index).nextInt(candidates.size()));
    }

    // ==================== A. чтение ====================

    @Test
    void balanceForRandomClientComesFromApiAndIsMarked() {
        ClientDto client = randomClient();
        // ADR-14: без слота clientId используется дефолт → помечается ASSUMPTION.
        bankApiProps.setDefaultClientId(client.id());
        String chat = "bal-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.BALANCE, Map.of()));

        assertTrue(reply.contains("Балансы клиента"), reply);
        for (String account : client.accounts()) {
            assertTrue(reply.contains(account), "счёт " + account + " в ответе: " + reply);
            dataset.balance(account).ifPresent(balance ->
                    assertTrue(reply.contains(balance.balance()),
                            "баланс " + balance.balance() + " в ответе: " + reply));
        }
        // Факты баланса помечены API_FACT, а id клиента — ASSUMPTION.
        assertTrue(countEvidence(chat, "API_FACT") >= 1, "есть факты API");
        assertTrue(countEvidence(chat, "ASSUMPTION") >= 1, "id клиента — допущение");
        assertTrue(countApiCalls(chat, BankApiPort.OP_BALANCE) >= 1);
        assertTrue(countSteps(chat) >= 1);
    }

    @Test
    void counterpartiesForRandomClientMatchDirectory() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "cp-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.LIST_COUNTERPARTIES,
                Map.of("clientId", String.valueOf(client.id()))));

        assertTrue(reply.contains(cp.name()), reply);
        assertTrue(reply.contains(cp.unp()), reply);
        assertTrue(countApiCalls(chat, BankApiPort.OP_COUNTERPARTIES) >= 1);
    }

    @Test
    void documentsWithStatusFilterReturnOnlyThatStatus() {
        ClientDto client = randomClient();
        DocumentDto seed = dataset.documents(client.id()).get(0);
        int statusId = seed.status().id();
        DocumentFilter filter = new DocumentFilter(null, statusId, null, null, null, 50, 0);
        int expected = dataset.documents(client.id(), filter).size();
        String chat = "docs-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()),
                        "statusId", String.valueOf(statusId))));

        assertTrue(expected >= 1, "у выбранного статуса есть документы");
        assertTrue(reply.contains("Нашёл документов: " + expected), reply);
        assertTrue(reply.contains(seed.status().name()), reply);
        assertTrue(countApiCalls(chat, BankApiPort.OP_DOCUMENTS) >= 1);
    }

    @Test
    void documentStatusByNumberIsReported() {
        ClientDto client = randomClient();
        DocumentDto seed = dataset.documents(client.id()).get(0);
        String number = seed.attribute("COMMON_COLUMNS_DOC_NUMBER");
        String chat = "status-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.DOCUMENT_STATUS,
                Map.of("clientId", String.valueOf(client.id()), "docNumber", number)));

        assertTrue(reply.contains(number), reply);
        assertTrue(reply.contains(seed.status().name()), reply);
        assertTrue(countApiCalls(chat, BankApiPort.OP_DOCUMENTS) >= 1);
    }

    // ==================== B. создание → «да» → Исполнен ====================

    @Test
    void createDocumentThenYesExecutesAndIsProvenByDatabase() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "doc-yes-" + UUID.randomUUID();

        String created = orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT,
                createSlots(client, cp)));
        assertTrue(created.contains("Черновик документа №"), created);
        assertEquals(SessionState.AWAITING_CONFIRMATION, state(chat));
        assertEquals("AWAITING_CONFIRMATION", draftStatus(chat));
        assertEquals("REQUESTED", confirmationState(chat));
        long bankId = bankDocumentId(chat);
        assertEquals(17000, bankApi.document(bankId).orElseThrow().status().id(),
                "до «да» документ в банке — черновик");

        String yes = orchestrator.handle("web", chat, intent(Intent.CONFIRM_PAYMENT,
                Map.of("answer", "да")));
        assertTrue(yes.contains("подписан и исполнен"), yes);

        // D+: подпись/исполнение только в истории с явным «да».
        assertEquals("EXECUTED", draftStatus(chat));
        assertEquals("GRANTED", confirmationState(chat));
        assertNotNull(confirmationBankId(chat), "банковский id подписанного документа");
        assertEquals(17041, bankApi.document(bankId).orElseThrow().status().id());
        assertTrue(countApiCalls(chat, BankApiPort.OP_DOCUMENT_SIGN) >= 1);
        assertTrue(countSteps(chat) >= 1);
    }

    // ==================== C. «нет» → черновик не подписан ====================

    @Test
    void createDocumentThenNoLeavesDraftUnsigned() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "doc-no-" + UUID.randomUUID();

        orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT, createSlots(client, cp)));
        long bankId = bankDocumentId(chat);

        String no = orchestrator.handle("web", chat, intent(Intent.CONFIRM_PAYMENT,
                Map.of("answer", "нет")));
        assertTrue(no.contains("Отменил"), no);

        assertEquals("CANCELLED", draftStatus(chat));
        assertEquals("DENIED", confirmationState(chat));
        assertNull(confirmationBankId(chat), "банковский id не записан без «да»");
        assertEquals(0, countApiCalls(chat, BankApiPort.OP_DOCUMENT_SIGN),
                "подписи не было");
        assertEquals(17000, bankApi.document(bankId).orElseThrow().status().id(),
                "документ в банке остался черновиком");
    }

    // ==================== D. молчание → TTL → отмена ====================

    @Test
    void silenceAfterTtlCancelsWithoutSigning() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "doc-ttl-" + UUID.randomUUID();

        orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT, createSlots(client, cp)));
        long bankId = bankDocumentId(chat);

        // TTL-джоба: отрицательный TTL сдвигает cutoff в будущее (без sleep).
        ConfirmationProperties props = new ConfirmationProperties();
        props.setTtl(Duration.ofMillis(-1000));
        int swept = new ConfirmationSweepJob(payments, documents, new SearchOfferRepository(jdbc), props)
                .sweepExpiredConfirmations();

        assertTrue(swept >= 1, "подтверждение закрыто TTL-джобой");
        assertEquals("CANCELLED", draftStatus(chat));
        assertEquals("SILENT_TIMEOUT", confirmationState(chat));
        assertEquals(SessionState.CANCELLED, state(chat));
        assertEquals(0, countApiCalls(chat, BankApiPort.OP_DOCUMENT_SIGN),
                "по молчанию подписи нет");
        assertEquals(17000, bankApi.document(bankId).orElseThrow().status().id());
    }

    // ==================== E. 500 → ретрай → отказ ====================

    @Test
    void signFailureRetriesThenRefusesWithoutExecution() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "doc-500-" + UUID.randomUUID();

        orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT, createSlots(client, cp)));
        long bankId = bankDocumentId(chat);
        bankApi.failAlways(BankApiPort.OP_DOCUMENT_SIGN);

        String reply = orchestrator.handle("web", chat, intent(Intent.CONFIRM_PAYMENT,
                Map.of("answer", "да")));

        assertTrue(reply.contains("НЕ подписан"), reply);
        assertEquals("CONFIRMED", draftStatus(chat), "«да» сохранено, но не исполнено");
        assertEquals("GRANTED", confirmationState(chat));
        assertNull(confirmationBankId(chat), "банковский id не записан при сбое");
        assertEquals(17000, bankApi.document(bankId).orElseThrow().status().id(),
                "в банке документ не исполнен");
        // Две попытки (первая + retry), обе зафиксированы в trace_api_call.
        assertTrue(countApiCalls(chat, BankApiPort.OP_DOCUMENT_SIGN) >= 2,
                "ретрай зафиксирован");
        assertTrue(countStepStatus(chat, "FAILED_RETRYABLE") >= 1, "первая попытка retryable");
        assertTrue(countStepStatus(chat, "FAILED_FATAL") >= 1, "итоговый отказ");
    }

    // ==================== F-компенсация: батарея на 5 случайных клиентах ====================

    static java.util.stream.IntStream fiveClients() {
        return java.util.stream.IntStream.range(0, 5);
    }

    /**
     * Полная батарея сквозных сценариев (D/D+) на каждом из 5 случайных
     * клиентов ×10-набора: чтение с фильтрами, создание → «да» → Исполнен,
     * «нет» → черновик, молчание → TTL → отмена, 500 → ретрай → отказ.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("fiveClients")
    void fullBatteryOnFiveRandomClients(int index) {
        ClientDto client = randomClient(index);

        // Чтение: баланс.
        bankApiProps.setDefaultClientId(client.id());
        String balChat = "bat-bal-" + index + "-" + UUID.randomUUID();
        String balReply = orchestrator.handle("web", balChat, intent(Intent.BALANCE, Map.of()));
        assertTrue(balReply.contains("Балансы клиента"), balReply);
        assertTrue(countApiCalls(balChat, BankApiPort.OP_BALANCE) >= 1);

        // Чтение: контрагенты.
        String cpChat = "bat-cp-" + index + "-" + UUID.randomUUID();
        String cpReply = orchestrator.handle("web", cpChat, intent(Intent.LIST_COUNTERPARTIES,
                Map.of("clientId", String.valueOf(client.id()))));
        assertTrue(cpReply.contains(dataset.counterparties(client.id()).get(0).name()), cpReply);

        // Чтение: документы с фильтром по статусу.
        DocumentDto seedDoc = dataset.documents(client.id()).get(0);
        String docsChat = "bat-docs-" + index + "-" + UUID.randomUUID();
        String docsReply = orchestrator.handle("web", docsChat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()),
                        "statusId", String.valueOf(seedDoc.status().id()))));
        assertTrue(docsReply.contains("Нашёл документов: "), docsReply);

        // Создание → «да» → Исполнен, с проверками БД (D+).
        String yesChat = "bat-yes-" + index + "-" + UUID.randomUUID();
        orchestrator.handle("web", yesChat, intent(Intent.CREATE_DOCUMENT,
                createSlots(client, dataset.counterparties(client.id()).get(0))));
        long yesBankId = bankDocumentId(yesChat);
        assertEquals("REQUESTED", confirmationState(yesChat));
        assertEquals(17000, bankApi.document(yesBankId).orElseThrow().status().id(),
                "до «да» — черновик");
        String yes = orchestrator.handle("web", yesChat,
                intent(Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        assertTrue(yes.contains("подписан и исполнен"), yes);
        assertEquals("EXECUTED", draftStatus(yesChat));
        assertEquals("GRANTED", confirmationState(yesChat));
        assertEquals(17041, bankApi.document(yesBankId).orElseThrow().status().id());
        assertTrue(countApiCalls(yesChat, BankApiPort.OP_DOCUMENT_SIGN) >= 1);
        assertTrue(countSteps(yesChat) >= 1);

        // Создание → «нет» → черновик не подписан.
        String noChat = "bat-no-" + index + "-" + UUID.randomUUID();
        orchestrator.handle("web", noChat, intent(Intent.CREATE_DOCUMENT,
                createSlots(client, dataset.counterparties(client.id()).get(0))));
        long noBankId = bankDocumentId(noChat);
        orchestrator.handle("web", noChat, intent(Intent.CONFIRM_PAYMENT, Map.of("answer", "нет")));
        assertEquals("CANCELLED", draftStatus(noChat));
        assertEquals("DENIED", confirmationState(noChat));
        assertNull(confirmationBankId(noChat), "без «да» банковского id нет");
        assertEquals(0, countApiCalls(noChat, BankApiPort.OP_DOCUMENT_SIGN));
        assertEquals(17000, bankApi.document(noBankId).orElseThrow().status().id());

        // Молчание → TTL → отмена.
        String ttlChat = "bat-ttl-" + index + "-" + UUID.randomUUID();
        orchestrator.handle("web", ttlChat, intent(Intent.CREATE_DOCUMENT,
                createSlots(client, dataset.counterparties(client.id()).get(0))));
        long ttlBankId = bankDocumentId(ttlChat);
        ConfirmationProperties ttlProps = new ConfirmationProperties();
        ttlProps.setTtl(Duration.ofMillis(-1000));
        assertTrue(new ConfirmationSweepJob(payments, documents, new SearchOfferRepository(jdbc), ttlProps)
                .sweepExpiredConfirmations() >= 1);
        assertEquals("CANCELLED", draftStatus(ttlChat));
        assertEquals("SILENT_TIMEOUT", confirmationState(ttlChat));
        assertEquals(0, countApiCalls(ttlChat, BankApiPort.OP_DOCUMENT_SIGN));
        assertEquals(17000, bankApi.document(ttlBankId).orElseThrow().status().id());

        // 500 → ретрай → отказ без исполнения.
        String failChat = "bat-500-" + index + "-" + UUID.randomUUID();
        orchestrator.handle("web", failChat, intent(Intent.CREATE_DOCUMENT,
                createSlots(client, dataset.counterparties(client.id()).get(0))));
        long failBankId = bankDocumentId(failChat);
        bankApi.failAlways(BankApiPort.OP_DOCUMENT_SIGN);
        String failed = orchestrator.handle("web", failChat,
                intent(Intent.CONFIRM_PAYMENT, Map.of("answer", "да")));
        assertTrue(failed.contains("НЕ подписан"), failed);
        assertEquals("CONFIRMED", draftStatus(failChat));
        assertEquals("GRANTED", confirmationState(failChat));
        assertEquals(17000, bankApi.document(failBankId).orElseThrow().status().id(),
                "при сбое исполнения нет");
        assertTrue(countApiCalls(failChat, BankApiPort.OP_DOCUMENT_SIGN) >= 2, "ретрай");
        bankApi.resetFailures();
    }

    // ==================== helpers ====================

    private static IntentRequest intent(Intent intent, Map<String, String> slots) {
        String raw = intent.name() + (slots.isEmpty() ? "" : " " + slots);
        return new IntentRequest(intent, slots, 1.0, raw);
    }

    private static Map<String, String> createSlots(ClientDto client, CounterpartyDto cp) {
        return Map.of(
                "clientId", String.valueOf(client.id()),
                "amountMinor", "123456",
                "counterpartyUnp", cp.unp(),
                "purpose", "Оплата по договору");
    }

    @Test
    void listDocumentsWithConcreteNumberShowsThatDocumentStatus() {
        // «Покажи документ 30000004»: модель может выбрать LIST_DOCUMENTS с
        // docNumber — код маршрутизирует на статус одного документа, а не список.
        ClientDto client = randomClient();
        DocumentDto seed = dataset.documents(client.id()).get(0);
        String number = seed.attribute("COMMON_COLUMNS_DOC_NUMBER");
        String chat = "doc-num-route-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()), "docNumber", number)));

        assertTrue(reply.contains(number), reply);
        assertTrue(reply.contains(seed.status().name()), reply);
        assertFalse(reply.contains("Нашёл документов"), "это не список: " + reply);
        assertEquals(SessionState.AWAITING_INTENT, state(chat));
    }

    // ==================== Wave: избранные/сумма/подсказка «оплати черновик» ====================

    @Test
    void favoriteFilterReturnsOnlyFavorites() {
        ClientDto client = randomClient();
        long favorites = dataset.documents(client.id()).stream()
                .filter(DocumentDto::isFavorite).count();
        String chat = "fav-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()), "isFavorite", "true")));

        if (favorites == 0) {
            assertTrue(reply.contains("нет"), reply);
            return;
        }
        assertTrue(reply.contains("Нашёл документов: " + favorites), reply);
        assertFalse(reply.contains("не избранный"), reply);
    }

    @Test
    void amountFilterCountsDocumentsAboveLimit() {
        ClientDto client = randomClient();
        // Суммы в атрибутах — «38297.22»; порог в минорных (модель считает в копейках).
        long above = dataset.documents(client.id()).stream()
                .map(d -> d.attribute("COMMON_COLUMNS_AMOUNT"))
                .filter(java.util.Objects::nonNull)
                .map(s -> s.replace(" ", "").replace(",", "."))
                .filter(s -> s.matches("\\d+(\\.\\d{1,2})?"))
                .mapToLong(s -> {
                    String[] p = s.split("\\.");
                    long frac = p.length > 1 ? Long.parseLong(p[1].length() == 1 ? p[1] + "0" : p[1]) : 0;
                    return Long.parseLong(p[0]) * 100 + frac;
                })
                .filter(v -> v > 20_000_00L).count();
        String chat = "amount-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()),
                        "amountLimit", "2000000", "amountCompare", "больше")));

        assertTrue(reply.contains("с суммой больше 20 000,00 BYN: " + above), reply);
    }

    @Test
    void newestDraftOfferedForSignatureAndYesCreatesDocument() {
        ClientDto client = randomClient();
        // Берём документ-черновик (17000), контрагент которого есть в справочнике клиента.
        DocumentDto draft = dataset.documents(client.id()).stream()
                .filter(d -> d.status().id() == 17000)
                .filter(d -> d.attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER") != null
                        && dataset.counterparties(client.id()).stream().anyMatch(c ->
                                c.unp().equals(d.attribute(
                                        "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER"))))
                .findFirst().orElse(null);
        if (draft == null) {
            return; // у клиента нет черновиков — кейс неприменим
        }
        String cp = draft.attribute("COMMON_COLUMNS_CONTRAGENT");
        String chat = "pay-draft-" + UUID.randomUUID();

        String offer = orchestrator.handle("web", chat, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()), "counterpartyName", cp)));
        assertTrue(offer.contains("Подписать и исполнить"), offer);
        String pending = sessions.find(sessionId(chat)).orElseThrow().pendingStep();
        assertTrue(pending.startsWith("pay.draft:"), pending);

        String yes = orchestrator.handle("web", chat, intent(Intent.CONFIRM_PAYMENT,
                Map.of("answer", "да")));
        assertTrue(yes.contains("Черновик документа № AI-"), yes);
        assertTrue(yes.contains(cp), "контрагент из черновика: " + yes);
        assertEquals(SessionState.AWAITING_CONFIRMATION, state(chat));

        // «нет» на предложение подписать найденный черновик — ничего не создаёт
        String chatNo = "pay-draft-no-" + UUID.randomUUID();
        orchestrator.handle("web", chatNo, intent(Intent.LIST_DOCUMENTS,
                Map.of("clientId", String.valueOf(client.id()), "counterpartyName", cp)));
        String no = orchestrator.handle("web", chatNo, intent(Intent.CONFIRM_PAYMENT,
                Map.of("answer", "нет")));
        assertTrue(no.contains("не создаю"), no);
        assertEquals(SessionState.AWAITING_INTENT, state(chatNo));
    }

    private UUID sessionId(String chat) {
        return jdbc.queryForObject("SELECT id FROM chat_session WHERE external_chat_id = ?",
                UUID.class, chat);
    }

    private SessionState state(String chat) {
        return sessions.find(sessionId(chat)).orElseThrow().state();
    }

    private UUID latestDraftId(String chat) {
        return jdbc.queryForObject(
                "SELECT id FROM document_draft WHERE session_id = ? "
                        + "ORDER BY created_at DESC LIMIT 1",
                UUID.class, sessionId(chat));
    }

    private String draftStatus(String chat) {
        return jdbc.queryForObject("SELECT status::text FROM document_draft WHERE id = ?",
                String.class, latestDraftId(chat));
    }

    private long bankDocumentId(String chat) {
        return jdbc.queryForObject("SELECT bank_document_id FROM document_draft WHERE id = ?",
                Long.class, latestDraftId(chat));
    }

    private String confirmationState(String chat) {
        return jdbc.queryForObject(
                "SELECT c.state::text FROM document_confirmation c "
                        + "JOIN document_draft d ON d.id = c.draft_id WHERE d.id = ? "
                        + "ORDER BY c.requested_at DESC LIMIT 1",
                String.class, latestDraftId(chat));
    }

    private Long confirmationBankId(String chat) {
        return jdbc.queryForObject(
                "SELECT c.bank_document_id FROM document_confirmation c "
                        + "JOIN document_draft d ON d.id = c.draft_id WHERE d.id = ? "
                        + "ORDER BY c.requested_at DESC LIMIT 1",
                Long.class, latestDraftId(chat));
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

    private long countEvidence(String chat, String source) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_evidence e "
                        + "JOIN trace_step s ON s.id = e.step_id "
                        + "JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND e.source::text = ?",
                Long.class, chat, source);
        return n == null ? 0 : n;
    }

    private long countSteps(String chat) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_step s JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ?",
                Long.class, chat);
        return n == null ? 0 : n;
    }

    private long countStepStatus(String chat, String status) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trace_step s JOIN chat_session cs ON cs.id = s.session_id "
                        + "WHERE cs.external_chat_id = ? AND s.status::text = ?",
                Long.class, chat, status);
        return n == null ? 0 : n;
    }

    // ==================== «создай документ такой же» (слот docNumber) ====================

    @Test
    void createDocumentFromReferenceNumberTakesCounterpartyFromClientsDirectory() {
        ClientDto client = randomClient();
        DocumentDto seed = dataset.documents(client.id()).get(0);
        String number = seed.attribute("COMMON_COLUMNS_DOC_NUMBER");
        String cpName = seed.attribute("COMMON_COLUMNS_CONTRAGENT");
        String chat = "doc-ref-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT,
                Map.of("clientId", String.valueOf(client.id()),
                        "docNumber", number, "amountMinor", "150000",
                        "dateFrom", "2026-11-14")));

        assertTrue(reply.contains("Черновик документа"), reply);
        assertTrue(reply.contains(cpName), "контрагент — из документа-образца: " + reply);
        assertEquals(SessionState.AWAITING_CONFIRMATION, state(chat));
        assertTrue(countApiCalls(chat, BankApiPort.OP_DOCUMENTS) >= 1);
    }

    @Test
    void asksOnlyForMissingAmountWhenCounterpartyGiven() {
        ClientDto client = randomClient();
        CounterpartyDto cp = dataset.counterparties(client.id()).get(0);
        String chat = "doc-amount-" + UUID.randomUUID();

        String reply = orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT,
                Map.of("counterpartyName", cp.name())));

        assertTrue(reply.contains("сумму"), reply);
        assertTrue(reply.contains("уже записал"), "названное не переспрашиваем: " + reply);
        assertEquals(SessionState.AWAITING_PAYMENT_DETAILS, state(chat));
        assertEquals("document.details:" + cp.name(),
                sessions.find(sessionId(chat)).orElseThrow().pendingStep(),
                "контрагент сохранён в ожидании, чтобы не переспрашивать");
    }

    @Test
    void replyWhileAwaitingDetailsContinuesCreateDocumentDespiteOtherIntent() {
        // bypass-путь без слота clientId работает с клиентом по умолчанию —
        // как в живом демо (ADR-14)
        long clientId = bankApiProps.getDefaultClientId();
        CounterpartyDto cp = dataset.counterparties(clientId).get(0);
        String chat = "doc-bypass-" + UUID.randomUUID();
        orchestrator.handle("web", chat, intent(Intent.CREATE_DOCUMENT,
                Map.of("counterpartyName", cp.name())));
        assertEquals(SessionState.AWAITING_PAYMENT_DETAILS, state(chat));

        // Модель ошибочно относит «1500 рублей» к SEARCH_TXNS — но сессия ждёт
        // детали документа, и ответ продолжает сценарий CREATE_DOCUMENT.
        CountingLlm llm = new CountingLlm(
                "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.9,\"slots\":{"
                        + "\"amountMinor\":\"150000\",\"currency\":\"BYN\"}}");
        com.enerjy.bankService.agent.nlu.NluExtractor nlu =
                new com.enerjy.bankService.agent.nlu.NluExtractor(
                        llm, new com.enerjy.bankService.agent.llm.PromptTemplates(), 0.6);
        RetryProperties retry = new RetryProperties();
        retry.setBackoff(Duration.ofMillis(10));
        AgentOrchestrator nluOrch = new AgentOrchestrator(null, bankApi, bankApiProps, documents,
                trace, sessions, payments, retry, nlu, llm,
                new com.enerjy.bankService.agent.llm.PromptTemplates(), null, null, null);

        String reply = nluOrch.handleTextReply("web", chat, "1500 рублей").text();

        assertTrue(reply.contains("Черновик документа"), reply);
        assertEquals(SessionState.AWAITING_CONFIRMATION, state(chat));
        assertEquals(1, llm.jsonCalls, "NLU вызван ровно один раз");
    }

    /** Подменный LlmClient: считает вызовы, возвращает заданный JSON. */
    private static final class CountingLlm implements com.enerjy.bankService.agent.llm.LlmClient {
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
            throw new com.enerjy.bankService.agent.llm.LlmUnavailableException("не используется");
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
