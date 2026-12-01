package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.ConfirmPaymentRequest;
import com.enerjy.bankService.bank.ConfirmPaymentResponse;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.DraftStatus;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.ErrorDto;
import com.enerjy.bankService.bank.ForecastRequest;
import com.enerjy.bankService.bank.ForecastResponse;
import com.enerjy.bankService.bank.PaymentDraftDto;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.bank.CancelDraftRequest;
import com.enerjy.bankService.bank.CancelDraftResponse;
import com.enerjy.bankService.bank.ContractValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.util.Optional;
import java.util.UUID;

/**
 * Операции мок-банка (MOCK_BANK_PLAN §4): 5 REST-операций по контрактам contracts/ops/*.
 * Каждый ответ — конверт {@link Envelope}; ошибки — из fixtures; валидация по JSON Schema
 * на входе и выходе; режимы/latency — через {@link MockModeService}; идемпотентность —
 * через {@link PaymentRepository} (UNIQUE idempotency_key).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankService {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final TypeReference<Envelope<Object>> ENVELOPE = new TypeReference<>() {};
    private static final TypeReference<Envelope<ForecastResponse>> FORECAST_ENVELOPE = new TypeReference<>() {};

    private final Contracts contracts;
    private final MockModeService mode;
    private final TransactionRepository transactions;
    private final DraftRepository drafts;
    private final PaymentRepository payments;

    // ==================== transactions.search ====================

    public Envelope<SearchTransactionsResponse> search(SearchTransactionsRequest request) {
        return execute("transactions.search", "transactions/search",
                "ops/transactions-search-request.schema.json",
                "ops/transactions-search-response.schema.json",
                toJson(request), () -> {
                    if (mode.modeFor("transactions.search") == MockBankProperties.Mode.EMPTY) {
                        return new Envelope<>(Envelope.Status.EMPTY,
                                new SearchTransactionsResponse(java.util.List.of(), 0, 20, 0, 0),
                                null, requestId(), now());
                    }
                    return new Envelope<>(Envelope.Status.OK, transactions.search(request), null, requestId(), now());
                });
    }

    // ==================== payments.drafts (create) ====================

    public Envelope<PaymentDraftDto> createDraft(CreateDraftRequest request) {
        return execute("payments.draft-create", "payments/draft.create",
                "ops/draft-create-request.schema.json",
                "ops/draft-create-response.schema.json",
                toJson(request), () -> {
                    Instant createdAt = now();
                    PaymentDraftDto draft = new PaymentDraftDto(
                            UUID.randomUUID().toString(),
                            request.accountId(),
                            request.amountMinor(),
                            request.currency(),
                            request.recipientUnp(),
                            request.recipientName(),
                            request.purpose(),
                            DraftStatus.DRAFT,
                            createdAt,
                            createdAt.plus(Duration.ofHours(24)),
                            UUID.randomUUID());
                    drafts.insert(draft, null);
                    return new Envelope<>(Envelope.Status.OK, draft, null, requestId(), now());
                });
    }

    // ==================== payments.drafts/{id}/confirm ====================

    public Envelope<ConfirmPaymentResponse> confirmPayment(String draftId, ConfirmPaymentRequest request,
                                                           UUID idempotencyKey) {
        return execute("payments.draft-confirm", "payments/draft.confirm",
                "ops/draft-confirm-request.schema.json",
                "ops/draft-confirm-response.schema.json",
                toJson(request), () -> happyConfirm(draftId, idempotencyKey));
    }

    private Envelope<ConfirmPaymentResponse> happyConfirm(String draftId, UUID idempotencyKey) {
        Optional<DraftRepository.Row> draftOpt = drafts.findById(UUID.fromString(draftId));
        if (draftOpt.isEmpty()) {
            return validationError("payments/draft.confirm", "Драфт не найден: " + draftId);
        }
        DraftRepository.Row draft = draftOpt.get();

        // Идемпотентность банка: тот же idempotency_key → тот же результат, без второго исполнения.
        Optional<String> previous = payments.findPaymentIdByKey(idempotencyKey);
        if (previous.isPresent()) {
            return new Envelope<>(Envelope.Status.OK,
                    new ConfirmPaymentResponse(previous.get(), ConfirmPaymentResponse.PaymentStatus.EXECUTED),
                    null, requestId(), now());
        }
        // Драфт уже исполнен (другой idempotency_key) → возвращаем существующий платёж, без второго.
        if (draft.status() == DraftStatus.EXECUTED) {
            Optional<String> executed = payments.findPaymentIdByDraft(draft.id());
            if (executed.isPresent()) {
                return new Envelope<>(Envelope.Status.OK,
                        new ConfirmPaymentResponse(executed.get(), ConfirmPaymentResponse.PaymentStatus.EXECUTED),
                        null, requestId(), now());
            }
        }
        if (draft.status() == DraftStatus.CANCELLED || draft.status() == DraftStatus.EXPIRED) {
            return conflictEnvelope("payments/draft.confirm");
        }
        String paymentId = "PAY-" + Year.now().getValue() + "-" + draft.id().toString().substring(0, 8).toUpperCase();
        payments.insert(paymentId, draft.id(), idempotencyKey);
        drafts.updateStatus(draft.id(), DraftStatus.EXECUTED);
        return new Envelope<>(Envelope.Status.OK,
                new ConfirmPaymentResponse(paymentId, ConfirmPaymentResponse.PaymentStatus.EXECUTED),
                null, requestId(), now());
    }

    // ==================== payments.drafts/{id}/cancel ====================

    public Envelope<CancelDraftResponse> cancelDraft(String draftId, CancelDraftRequest request) {
        return execute("payments.draft-cancel", "payments/draft.cancel",
                "ops/draft-cancel-request.schema.json",
                "ops/draft-cancel-response.schema.json",
                toJson(request), () -> {
                    Optional<DraftRepository.Row> draftOpt = drafts.findById(UUID.fromString(draftId));
                    if (draftOpt.isEmpty()) {
                        return validationError("payments/draft.cancel", "Драфт не найден: " + draftId);
                    }
                    drafts.updateStatus(UUID.fromString(draftId), DraftStatus.CANCELLED);
                    return new Envelope<>(Envelope.Status.OK,
                            new CancelDraftResponse(draftId, DraftStatus.CANCELLED), null, requestId(), now());
                });
    }

    // ==================== forecast.get ====================

    public Envelope<ForecastResponse> getForecast(ForecastRequest request) {
        return execute("forecast.get", "forecast/get",
                "ops/forecast-get-request.schema.json",
                "ops/forecast-get-response.schema.json",
                toJson(request), () -> {
                    String fixture = contracts.readFixture("forecast/get/response.ok.json");
                    Envelope<ForecastResponse> template = MAPPER.readValue(fixture, FORECAST_ENVELOPE);
                    return new Envelope<>(template.status(), template.payload(), template.error(), requestId(), now());
                });
    }

    // ==================== общая логика режима/валидации/трейса ====================

    private <T> Envelope<T> execute(String operation, String dir, String reqSchema, String respSchema,
                                    String requestBody, java.util.function.Supplier<Envelope<T>> happy) {
        sleepQuietly(mode.latency());
        boolean fail = mode.shouldFail(operation);
        Envelope<T> envelope;
        if (fail) {
            envelope = errorEnvelope(operation, dir);
        } else {
            try {
                ContractValidator.validate(contracts.schemaUri(reqSchema), requestBody);
                envelope = happy.get();
            } catch (ContractValidator.ContractViolation e) {
                log.warn("Мок-банк: нарушение контракта запроса {}: {}", operation, e.getMessage());
                envelope = validationError(operation, e.getMessage());
            }
        }
        validateResponse(respSchema, toJson(envelope), envelope.status());
        log.debug("Мок-банк: {} -> {}", operation, envelope.status());
        return envelope;
    }

    private void validateResponse(String responseSchema, String responseBody, Envelope.Status status) {
        try {
            if (status == Envelope.Status.UPSTREAM_ERROR) {
                ContractValidator.validate(contracts.schemaUri("envelope.schema.json"), responseBody);
            } else {
                ContractValidator.validate(contracts.schemaUri(responseSchema), responseBody);
            }
        } catch (ContractValidator.ContractViolation e) {
            throw new IllegalStateException("Мок-банк: ответ не соответствует схеме: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> Envelope<T> errorEnvelope(String operation, String dir) {
        return envelopeFromFixture(operation, dir + "/response.error.json");
    }

    @SuppressWarnings("unchecked")
    private <T> Envelope<T> conflictEnvelope(String dir) {
        return envelopeFromFixture(dir, dir + "/response.conflict.json");
    }

    @SuppressWarnings("unchecked")
    private <T> Envelope<T> envelopeFromFixture(String operation, String path) {
        try {
            Envelope<Object> template = MAPPER.readValue(contracts.readFixture(path), ENVELOPE);
            ErrorDto error = template.error();
            if (error == null) {
                throw new IllegalStateException("Fixture без error: " + path);
            }
            return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null, error, requestId(), now());
        } catch (Exception e) {
            throw new IllegalStateException("Мок-банк: не удалось разобрать fixture ошибки " + path, e);
        }
    }

    private <T> Envelope<T> validationError(String operation, String message) {
        return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null,
                new ErrorDto(com.enerjy.bankService.bank.ErrorCode.VALIDATION, 400, message, false, operation),
                requestId(), now());
    }

    private String toJson(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    private String requestId() {
        return "req-mockbank-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Instant now() {
        return Instant.now();
    }

    private void sleepQuietly(Duration d) {
        if (d == null || d.isZero() || d.isNegative()) {
            return;
        }
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}