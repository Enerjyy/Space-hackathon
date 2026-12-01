package com.enerjy.bankService.bank;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.enerjy.bankService.trace.TraceSink;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Мок-API банка (ADR-3, §6 карты). <b>Больше не Spring-бин</b> (Wave 5): рабочий
 * путь — {@code HttpClientBankAdapter} к отдельному сервису мок-банка. Этот класс
 * остаётся как in-memory fake для юнит-тестов (конструируется вручную), читaет
 * fixtures из contracts/**.json и синтетику генератора с фиксированным seed,
 * поддерживает режимы happy/empty/error500/flaky (глобально и per-operation).
 *
 * Каждый вызов логируется в trace_api_call так же, как будет логировать реальный API
 * (is_mock = true). Запрос валидируется по JSON Schema на входе, ответ — на выходе (§4.1).
 *
 * Идемпотентность уровня банка: повторный draft.confirm с тем же idempotency_key
 * возвращает тот же результат без второго исполнения (§7 карты, Wave 2).
 */
@Slf4j
public class MockBankAdapter implements BankPort {

    /** Jackson 3 для сериализации/разбора JSON (null-поля отсекает @JsonInclude на конверте и запросе поиска). */
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final MockProperties properties;
    private final TraceSink trace;
    private final Contracts contracts;
    private final SyntheticDataGenerator generator;

    /** Счётчики вызовов для режима flaky (N-й вызов операции → 500, следующий → OK). */
    private final Map<String, AtomicInteger> flakyCounters = new ConcurrentHashMap<>();

    /** Состояние «банка»: драфты и результаты исполненных платежей по idempotency_key. */
    private final Map<String, PaymentDraftDto> drafts = new ConcurrentHashMap<>();
    private final Map<UUID, ConfirmPaymentResponse> executedByIdempotencyKey = new ConcurrentHashMap<>();

    public MockBankAdapter(MockProperties properties, TraceSink trace, Contracts contracts) {
        this.properties = properties;
        this.trace = trace;
        this.contracts = contracts;
        this.generator = new SyntheticDataGenerator();
    }

    // ---- BankPort ----

    @Override
    public Envelope<SearchTransactionsResponse> searchTransactions(SearchTransactionsRequest request) {
        String requestBody = toJson(request);
        return execute(OP_SEARCH, requestBody, "ops/transactions-search-request.schema.json",
                "ops/transactions-search-response.schema.json",
                () -> {
                    if (modeFor(OP_SEARCH) == MockProperties.Mode.EMPTY) {
                        // Честный пустой ответ: ничего не найдено, не имитируем данные.
                        return new Envelope<>(Envelope.Status.EMPTY,
                                new SearchTransactionsResponse(java.util.List.of(), 0, 20, 0, 0),
                                null, requestId(), now());
                    }
                    return new Envelope<>(Envelope.Status.OK, generator.search(request), null, requestId(), now());
                });
    }

    @Override
    public Envelope<PaymentDraftDto> createDraft(CreateDraftRequest request) {
        return execute(OP_DRAFT_CREATE, toJson(request), "ops/draft-create-request.schema.json",
                "ops/draft-create-response.schema.json",
                () -> {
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
                    drafts.put(draft.draftId(), draft);
                    return new Envelope<>(Envelope.Status.OK, draft, null, requestId(), now());
                });
    }

    @Override
    public Envelope<ConfirmPaymentResponse> confirmPayment(ConfirmPaymentRequest request) {
        return execute(OP_DRAFT_CONFIRM, toJson(request), "ops/draft-confirm-request.schema.json",
                "ops/draft-confirm-response.schema.json",
                () -> happyConfirm(request));
    }

    @Override
    public Envelope<CancelDraftResponse> cancelDraft(CancelDraftRequest request) {
        return execute(OP_DRAFT_CANCEL, toJson(request), "ops/draft-cancel-request.schema.json",
                "ops/draft-cancel-response.schema.json",
                () -> {
                    PaymentDraftDto draft = drafts.get(request.draftId());
                    if (draft == null) {
                        return validationError(OP_DRAFT_CANCEL, "Драфт не найден: " + request.draftId());
                    }
                    drafts.put(request.draftId(), withStatus(draft, DraftStatus.CANCELLED));
                    return new Envelope<>(Envelope.Status.OK,
                            new CancelDraftResponse(request.draftId(), DraftStatus.CANCELLED),
                            null, requestId(), now());
                });
    }

    @Override
    public Envelope<ForecastResponse> getForecast(ForecastRequest request) {
        return execute(OP_FORECAST, toJson(request), "ops/forecast-get-request.schema.json",
                "ops/forecast-get-response.schema.json",
                () -> happyForecast(request));
    }

    // ---- общая логика режима/трейса/валидации ----

    private <T> Envelope<T> execute(String operation, String requestBody, String requestSchema,
                                    String responseSchema, Supplier<Envelope<T>> happy) {
        boolean fail = shouldFail(operation);
        Envelope<T> envelope;
        if (fail) {
            envelope = errorEnvelope(operation);
        } else {
            try {
                ContractValidator.validate(contracts.schemaUri(requestSchema), requestBody);
                envelope = happy.get();
            } catch (ContractValidator.ContractViolation e) {
                log.warn("Мок: нарушение контракта запроса {}: {}", operation, e.getMessage());
                envelope = validationError(operation, e.getMessage());
            }
        }
        String responseBody = toJson(envelope);
        validateResponse(responseSchema, responseBody, envelope.status());
        long apiCallId = trace.recordApiCall(operation, requestBody, responseBody,
                envelope.status().name(),
                envelope.error() != null ? envelope.error().errorCode().name() : null,
                true);
        log.debug("Мок: {} -> {} (apiCallId={})", operation, envelope.status(), apiCallId);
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
            // Свой ответ не сошёлся со схемой — это баг мока, молчать нельзя.
            throw new IllegalStateException("Мок: ответ не соответствует схеме: " + e.getMessage(), e);
        }
    }

    private boolean shouldFail(String operation) {
        MockProperties.Mode mode = modeFor(operation);
        return switch (mode) {
            case ERROR500 -> true;
            case FLAKY -> flakyCounters.computeIfAbsent(operation, k -> new AtomicInteger())
                    .incrementAndGet() <= properties.getFlakyFailures();
            default -> false; // HAPPY, EMPTY (empty осмыслен только для поиска — см. searchTransactions)
        };
    }

    /** Короткий ключ для per-operation настроек: transactions.search -> search. */
    public static String operationKey(String operation) {
        return switch (operation) {
            case OP_SEARCH -> "search";
            case OP_DRAFT_CREATE -> "draft-create";
            case OP_DRAFT_CONFIRM -> "draft-confirm";
            case OP_DRAFT_CANCEL -> "draft-cancel";
            case OP_FORECAST -> "forecast";
            default -> operation;
        };
    }

    private MockProperties.Mode modeFor(String operation) {
        return properties.modeFor(operationKey(operation));
    }

    // ---- happy-пути ----

    private Envelope<ConfirmPaymentResponse> happyConfirm(ConfirmPaymentRequest request) {
        PaymentDraftDto draft = drafts.get(request.draftId());
        if (draft == null) {
            return validationError(OP_DRAFT_CONFIRM, "Драфт не найден: " + request.draftId());
        }
        // Идемпотентность банка: тот же idempotency_key — тот же результат, без второго исполнения.
        ConfirmPaymentResponse previous = executedByIdempotencyKey.get(draft.idempotencyKey());
        if (previous != null) {
            return new Envelope<>(Envelope.Status.OK, previous, null, requestId(), now());
        }
        if (draft.status() == DraftStatus.CANCELLED || draft.status() == DraftStatus.EXPIRED) {
            return conflictEnvelope(OP_DRAFT_CONFIRM);
        }
        ConfirmPaymentResponse response = new ConfirmPaymentResponse(
                "PAY-" + Year.now().getValue() + "-" + draft.draftId().substring(0, 8).toUpperCase(),
                ConfirmPaymentResponse.PaymentStatus.EXECUTED);
        drafts.put(draft.draftId(), withStatus(draft, DraftStatus.EXECUTED));
        executedByIdempotencyKey.put(draft.idempotencyKey(), response);
        return new Envelope<>(Envelope.Status.OK, response, null, requestId(), now());
    }

    private Envelope<ForecastResponse> happyForecast(ForecastRequest request) {
        // Прогноз берём из fixture: воспроизводимое демо (цифры в Wave 3 считает код, ADR-7).
        String fixture = contracts.readFixture("forecast/get/response.ok.json");
        Envelope<ForecastResponse> envelope = MAPPER.readValue(fixture, new TypeReference<>() {
        });
        return new Envelope<>(envelope.status(), envelope.payload(), envelope.error(), requestId(), now());
    }

    // ---- конверты ошибок из fixtures ----

    /** Ошибка из fixture operationDir/response.error.json (свежие requestId/ts). */
    @SuppressWarnings("unchecked")
    private <T> Envelope<T> errorEnvelope(String operation) {
        return envelopeFromFixture(fixturePath(operation, "response.error.json"));
    }

    private <T> Envelope<T> conflictEnvelope(String operation) {
        return envelopeFromFixture(fixturePath(operation, "response.conflict.json"));
    }

    @SuppressWarnings("unchecked")
    private <T> Envelope<T> envelopeFromFixture(String path) {
        try {
            Envelope<Object> template = MAPPER.readValue(contracts.readFixture(path), new TypeReference<>() {
            });
            ErrorDto error = template.error();
            if (error == null) {
                throw new IllegalStateException("Fixture без error: " + path);
            }
            return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null, error, requestId(), now());
        } catch (Exception e) {
            throw new IllegalStateException("Мок: не удалось разобрать fixture ошибки " + path, e);
        }
    }

    private <T> Envelope<T> validationError(String operation, String message) {
        return new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null,
                new ErrorDto(ErrorCode.VALIDATION, 400, message, false, operation),
                requestId(), now());
    }

    private String fixturePath(String operation, String fileName) {
        String dir = switch (operation) {
            case OP_SEARCH -> "transactions/search";
            case OP_DRAFT_CREATE -> "payments/draft.create";
            case OP_DRAFT_CONFIRM -> "payments/draft.confirm";
            case OP_DRAFT_CANCEL -> "payments/draft.cancel";
            case OP_FORECAST -> "forecast/get";
            default -> throw new IllegalStateException("Неизвестная операция мока: " + operation);
        };
        return dir + "/" + fileName;
    }

    // ---- утилиты ----

    private PaymentDraftDto withStatus(PaymentDraftDto draft, DraftStatus status) {
        return new PaymentDraftDto(draft.draftId(), draft.accountId(), draft.amountMinor(),
                draft.currency(), draft.recipientUnp(), draft.recipientName(), draft.purpose(),
                status, draft.createdAt(), draft.expiresAt(), draft.idempotencyKey());
    }

    private String toJson(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    private String requestId() {
        return "req-mock-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Instant now() {
        return Instant.now();
    }
}
