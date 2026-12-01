package com.enerjy.bankService.bank.http;

import com.enerjy.bankService.bank.BankPort;
import com.enerjy.bankService.bank.CancelDraftRequest;
import com.enerjy.bankService.bank.CancelDraftResponse;
import com.enerjy.bankService.bank.ConfirmPaymentRequest;
import com.enerjy.bankService.bank.ConfirmPaymentResponse;
import com.enerjy.bankService.bank.ContractValidator;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.ErrorCode;
import com.enerjy.bankService.bank.ErrorDto;
import com.enerjy.bankService.bank.ForecastRequest;
import com.enerjy.bankService.bank.ForecastResponse;
import com.enerjy.bankService.bank.PaymentDraftDto;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.trace.TraceSink;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

/**
 * Реализация {@link BankPort} поверх HTTP к отдельному сервису мок-банка
 * (MOCK_BANK_PLAN §7.1, ADR-3 Wave 5). Профиль {@code mock}.
 *
 * Гарантии:
 * - ошибки НЕ бросаются: сетевой сбой / таймаут / 5xx → {@code Envelope.UPSTREAM_ERROR}
 *   с {@link ErrorCode} ({@code UPSTREAM_500}/{@code TIMEOUT}), чтобы политика ретраев
 *   осталась в оркестраторе (§6 карты);
 * - запрос и ответ валидируются по JSON Schema (через {@link ContractValidator});
 * - каждый вызов логируется в trace_api_call (is_mock=true) — как у настоящего банка;
 * - confirm передаёт {@code Idempotency-Key} (идемпотентность банка).
 */
@Slf4j
@Component
@Profile("mock")
public class HttpClientBankAdapter implements BankPort {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<Envelope<SearchTransactionsResponse>> SEARCH = new TypeReference<>() {};
    private static final TypeReference<Envelope<PaymentDraftDto>> DRAFT = new TypeReference<>() {};
    private static final TypeReference<Envelope<ConfirmPaymentResponse>> CONFIRM = new TypeReference<>() {};
    private static final TypeReference<Envelope<CancelDraftResponse>> CANCEL = new TypeReference<>() {};
    private static final TypeReference<Envelope<ForecastResponse>> FORECAST = new TypeReference<>() {};

    private final MockBankProperties props;
    private final Contracts contracts;
    private final TraceSink trace;
    private final HttpClient http;

    public HttpClientBankAdapter(MockBankProperties props, Contracts contracts, TraceSink trace) {
        this.props = props;
        this.contracts = contracts;
        this.trace = trace;
        this.http = HttpClient.newBuilder()
                .connectTimeout(props.getTimeout())
                .build();
    }

    @Override
    public Envelope<SearchTransactionsResponse> searchTransactions(SearchTransactionsRequest request) {
        return call(OP_SEARCH, "/transactions/search",
                "ops/transactions-search-request.schema.json",
                "ops/transactions-search-response.schema.json",
                toJson(request), SEARCH, null);
    }

    @Override
    public Envelope<PaymentDraftDto> createDraft(CreateDraftRequest request) {
        return call(OP_DRAFT_CREATE, "/payments/drafts",
                "ops/draft-create-request.schema.json",
                "ops/draft-create-response.schema.json",
                toJson(request), DRAFT, null);
    }

    @Override
    public Envelope<ConfirmPaymentResponse> confirmPayment(ConfirmPaymentRequest request) {
        String key = request.confirmationId() != null
                ? request.confirmationId().toString()
                : UUID.nameUUIDFromBytes(("draft:" + request.draftId()).getBytes()).toString();
        return call(OP_DRAFT_CONFIRM, "/payments/drafts/" + request.draftId() + "/confirm",
                "ops/draft-confirm-request.schema.json",
                "ops/draft-confirm-response.schema.json",
                toJson(request), CONFIRM, key);
    }

    @Override
    public Envelope<CancelDraftResponse> cancelDraft(CancelDraftRequest request) {
        return call(OP_DRAFT_CANCEL, "/payments/drafts/" + request.draftId() + "/cancel",
                "ops/draft-cancel-request.schema.json",
                "ops/draft-cancel-response.schema.json",
                toJson(request), CANCEL, null);
    }

    @Override
    public Envelope<ForecastResponse> getForecast(ForecastRequest request) {
        return call(OP_FORECAST, "/forecast",
                "ops/forecast-get-request.schema.json",
                "ops/forecast-get-response.schema.json",
                toJson(request), FORECAST, null);
    }

    // ==================== общий вызов ====================

    private <T> Envelope<T> call(String operation, String path, String reqSchema, String respSchema,
                                 String requestBody, TypeReference<Envelope<T>> type, String idempotencyKey) {
        // Валидация запроса по схеме (как у настоящего банка на входе).
        try {
            ContractValidator.validate(contracts.schemaUri(reqSchema), requestBody);
        } catch (ContractValidator.ContractViolation e) {
            Envelope<T> env = validationError(operation, e.getMessage());
            logCall(operation, requestBody, env);
            return env;
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(props.getBaseUrl() + path))
                .header("Content-Type", "application/json")
                .timeout(props.getTimeout())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody));
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }

        String responseBody;
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            responseBody = response.body();
        } catch (java.net.http.HttpTimeoutException e) {
            Envelope<T> env = errorEnvelope(operation, ErrorCode.TIMEOUT, 504, "Мок-банк не ответил за " + props.getTimeout(), true);
            logCall(operation, requestBody, env);
            return env;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Envelope<T> env = errorEnvelope(operation, ErrorCode.UPSTREAM_500, 502, "Вызов мок-банка прерван", true);
            logCall(operation, requestBody, env);
            return env;
        } catch (Exception e) {
            Envelope<T> env = errorEnvelope(operation, ErrorCode.UPSTREAM_500, 502, "Мок-банк недоступен: " + e.getMessage(), true);
            logCall(operation, requestBody, env);
            return env;
        }

        Envelope<T> envelope;
        try {
            envelope = MAPPER.readValue(responseBody, type);
            // Валидация ответа по схеме.
            String schema = envelope.status() == Envelope.Status.UPSTREAM_ERROR
                    ? "envelope.schema.json" : respSchema;
            ContractValidator.validate(contracts.schemaUri(schema), responseBody);
        } catch (Exception e) {
            Envelope<T> env = errorEnvelope(operation, ErrorCode.UPSTREAM_500, 502,
                    "Невалидный ответ мок-банка: " + e.getMessage(), false);
            logCall(operation, requestBody, env);
            return env;
        }
        logCall(operation, requestBody, envelope);
        return envelope;
    }

    private <T> void logCall(String operation, String requestBody, Envelope<T> envelope) {
        String responseBody = toJson(envelope);
        trace.recordApiCall(operation, requestBody, responseBody,
                envelope.status().name(),
                envelope.error() != null ? envelope.error().errorCode().name() : null,
                true);
        log.debug("Мок-банк(HTTP): {} -> {}", operation, envelope.status());
    }

    private <T> Envelope<T> validationError(String operation, String message) {
        return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null,
                new ErrorDto(ErrorCode.VALIDATION, 400, message, false, operation),
                "req-" + UUID.randomUUID(), Instant.now());
    }

    private <T> Envelope<T> errorEnvelope(String operation, ErrorCode code, int httpStatus, String message, boolean retryable) {
        return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null,
                new ErrorDto(code, httpStatus, message, retryable, operation),
                "req-" + UUID.randomUUID(), Instant.now());
    }

    private String toJson(Object value) {
        return MAPPER.writeValueAsString(value);
    }
}