package com.enerjy.bankService.bank;

import com.enerjy.bankService.testsupport.RecordingTraceSink;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 2: режимы мока happy/empty/error500/flaky (глобально и per-operation),
 * fixtures + JSON Schema на входе/выходе, trace_api_call с is_mock=true,
 * идемпотентность уровня банка.
 */
class MockBankAdapterTest {

    private static final Path CONTRACTS = Path.of("..", "contracts").toAbsolutePath().normalize();

    private final RecordingTraceSink trace = new RecordingTraceSink();
    private final MockProperties props = new MockProperties();
    private final MockBankAdapter adapter = adapterFor(props, trace);

    private static MockBankAdapter adapterFor(MockProperties props, RecordingTraceSink trace) {
        return new MockBankAdapter(props, trace, new Contracts(CONTRACTS.toString()));
    }

    private static SearchTransactionsRequest searchAll(String query) {
        return new SearchTransactionsRequest(SyntheticDataGenerator.ACCOUNT_ID,
                SyntheticDataGenerator.HISTORY_START, Instant.parse("2026-12-31T00:00:00Z"),
                query, null, null, 0, 20);
    }

    private static CreateDraftRequest draft() {
        return new CreateDraftRequest(SyntheticDataGenerator.ACCOUNT_ID, 120000, "BYN",
                "193000003", "ООО «Поставщик-Синт»", "Оплата по счёту SYN-2026-114");
    }

    // ---------- happy ----------

    @Test
    void happySearchReturnsDeterministicSynthetics() {
        var response = adapter.searchTransactions(searchAll(null));
        assertEquals(Envelope.Status.OK, response.status());
        assertTrue(response.payload().totalElements() > 0);
        // Валидация на выходе уже прошла внутри адаптера; ещё раз — наружным прогоном:
        var second = adapterFor(new MockProperties(), new RecordingTraceSink())
                .searchTransactions(searchAll(null));
        assertEquals(ContractValidator.toJson(response.payload()), ContractValidator.toJson(second.payload()),
                "Один seed — идентичный ответ");
    }

    @Test
    void happyTraceLogsApiCallWithIsMockTrue() {
        adapter.searchTransactions(searchAll(null));
        assertEquals(1, trace.calls.size());
        var call = trace.calls.get(0);
        assertEquals(BankPort.OP_SEARCH, call.operation());
        assertTrue(call.isMock(), "Мок логирует себя как is_mock=true");
        assertEquals("OK", call.envelopeStatus());
        assertTrue(call.requestBody().contains("\"accountId\""));
    }

    // ---------- empty ----------

    @Test
    void emptyModeGivesHonestEmptyEnvelope() {
        props.setMode(MockProperties.Mode.EMPTY);
        var response = adapter.searchTransactions(searchAll(null));
        assertEquals(Envelope.Status.EMPTY, response.status());
        assertTrue(response.payload().items().isEmpty());
        assertEquals(0, response.payload().totalElements());
    }

    // ---------- error500 ----------

    @Test
    void error500ModeFailsEveryCallWithUpstreamError() {
        props.setMode(MockProperties.Mode.ERROR500);
        var search = adapter.searchTransactions(searchAll(null));
        assertEquals(Envelope.Status.UPSTREAM_ERROR, search.status());
        assertEquals(ErrorCode.UPSTREAM_500, search.error().errorCode());
        assertTrue(search.error().retryable());

        var draft = adapter.createDraft(draft());
        assertEquals(Envelope.Status.UPSTREAM_ERROR, draft.status());

        assertEquals(2, trace.calls.size());
        assertTrue(trace.calls.stream().allMatch(c -> "UPSTREAM_ERROR".equals(c.envelopeStatus())));
    }

    // ---------- flaky ----------

    @Test
    void flakyModeFailsNthCallThenRecovers() {
        props.setMode(MockProperties.Mode.FLAKY);
        props.setFlakyFailures(1);
        assertEquals(Envelope.Status.UPSTREAM_ERROR, adapter.searchTransactions(searchAll(null)).status());
        assertEquals(Envelope.Status.OK, adapter.searchTransactions(searchAll(null)).status(),
                "Следующий после сбоя вызов — OK");
        assertEquals(Envelope.Status.OK, adapter.searchTransactions(searchAll(null)).status());
    }

    @Test
    void perOperationModeOverridesGlobal() {
        props.setMode(MockProperties.Mode.HAPPY);
        props.getOperations().put("draft-confirm", MockProperties.Mode.ERROR500);
        var create = adapter.createDraft(draft());
        assertEquals(Envelope.Status.OK, create.status(), "draft-create остался happy");
        var confirm = adapter.confirmPayment(new ConfirmPaymentRequest(
                create.payload().draftId(), java.util.UUID.randomUUID()));
        assertEquals(Envelope.Status.UPSTREAM_ERROR, confirm.status(), "draft-confirm в error500");
    }

    // ---------- платежи: жизненный цикл и идемпотентность банка ----------

    @Test
    void draftLifecycleCreateConfirmExecutes() {
        var create = adapter.createDraft(draft());
        assertEquals(DraftStatus.DRAFT, create.payload().status());

        var confirm = adapter.confirmPayment(new ConfirmPaymentRequest(
                create.payload().draftId(), java.util.UUID.randomUUID()));
        assertEquals(Envelope.Status.OK, confirm.status());
        assertEquals(ConfirmPaymentResponse.PaymentStatus.EXECUTED, confirm.payload().status());
        assertTrue(confirm.payload().paymentId().startsWith("PAY-2026-"));
    }

    @Test
    void duplicateConfirmWithSameIdempotencyKeyReturnsSameResult() {
        var create = adapter.createDraft(draft());
        var first = adapter.confirmPayment(new ConfirmPaymentRequest(
                create.payload().draftId(), java.util.UUID.randomUUID()));
        // Повторный confirm того же драфта (тот же idempotency_key в «банке»):
        var second = adapter.confirmPayment(new ConfirmPaymentRequest(
                create.payload().draftId(), java.util.UUID.randomUUID()));
        assertEquals(Envelope.Status.OK, second.status());
        assertEquals(first.payload().paymentId(), second.payload().paymentId(),
                "Идемпотентность: тот же результат, второго платежа нет");
        // вызовов было два, но исполнение — одно (вторая строка трейса — кэшированный ответ)
        assertEquals(2, trace.calls.stream()
                .filter(c -> BankPort.OP_DRAFT_CONFIRM.equals(c.operation())).count());
    }

    @Test
    void confirmAfterCancelReturnsConflict() {
        var create = adapter.createDraft(draft());
        var cancel = adapter.cancelDraft(new CancelDraftRequest(
                create.payload().draftId(), "Пользователь отказался от платежа"));
        assertEquals(DraftStatus.CANCELLED, cancel.payload().status());

        var confirm = adapter.confirmPayment(new ConfirmPaymentRequest(
                create.payload().draftId(), java.util.UUID.randomUUID()));
        assertEquals(Envelope.Status.UPSTREAM_ERROR, confirm.status());
        assertEquals(ErrorCode.CONFLICT, confirm.error().errorCode());
    }

    // ---------- fixtures и схемы ----------

    @Test
    void errorEnvelopeComesFromContractFixture() {
        props.setMode(MockProperties.Mode.ERROR500);
        var response = adapter.searchTransactions(searchAll(null));
        assertEquals("Симуляция сбоя внутреннего сервиса банка (mock.mode=error500)",
                response.error().message(), "Сообщение взято из contracts/transactions/search/response.error.json");
    }

    @Test
    void forecastFixtureIsReproducible() {
        var first = adapter.getForecast(new ForecastRequest(
                SyntheticDataGenerator.ACCOUNT_ID, 28, java.time.LocalDate.parse("2026-11-21")));
        var second = adapter.getForecast(new ForecastRequest(
                SyntheticDataGenerator.ACCOUNT_ID, 28, java.time.LocalDate.parse("2026-11-21")));
        assertEquals(Envelope.Status.OK, first.status());
        assertEquals(ContractValidator.toJson(first.payload()), ContractValidator.toJson(second.payload()));
        assertEquals(4, first.payload().periods().size());
        assertTrue(first.payload().dataGaps().isEmpty());
    }
}
