package com.enerjy.bankService.bank;

/**
 * Порт «банка» (§3 карты задачи). Единственная точка обращения слоя агента к данным.
 * ADR-3: реализация подбирается профилем Spring — сейчас MockBankAdapter,
 * при появлении реального API — RealBankAdapter с тем же интерфейсом.
 *
 * Каждый вызов отвечает конвертом {@link Envelope} (§4.1): OK / EMPTY / UPSTREAM_ERROR / PARTIAL.
 * Ошибки и ретраи не бросаются исключениями — они выражены статусами конверта,
 * политику ретраев держит оркестратор (§6 карты).
 */
public interface BankPort {

    /** Идентификаторы операций — ключи trace_api_call.operation и per-operation режимов мока. */
    String OP_SEARCH = "transactions.search";
    String OP_DRAFT_CREATE = "payments.draft-create";
    String OP_DRAFT_CONFIRM = "payments.draft-confirm";
    String OP_DRAFT_CANCEL = "payments.draft-cancel";
    String OP_FORECAST = "forecast.get";

    Envelope<SearchTransactionsResponse> searchTransactions(SearchTransactionsRequest request);

    Envelope<PaymentDraftDto> createDraft(CreateDraftRequest request);

    Envelope<ConfirmPaymentResponse> confirmPayment(ConfirmPaymentRequest request);

    Envelope<CancelDraftResponse> cancelDraft(CancelDraftRequest request);

    Envelope<ForecastResponse> getForecast(ForecastRequest request);
}
