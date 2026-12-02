package com.enerjy.bankService.mockbank;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Режимы сбоев мок-банка (MOCK_BANK_PLAN §6): happy/empty/error500/flaky
 * (глобально + per-operation), latency. Flaky-счётчики — на операцию.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MockModeService {

    private final MockBankProperties properties;

    /** Счётчики вызовов для FLAKY (N-й вызов операции → 500, следующий → OK). */
    private final Map<String, AtomicInteger> flakyCounters = new ConcurrentHashMap<>();

    /** Короткий ключ операции: payments.draft-create -> draft-create. */
    public static String operationKey(String operation) {
        return switch (operation) {
            case "transactions.search" -> "search";
            case "payments.draft-create" -> "draft-create";
            case "payments.draft-confirm" -> "draft-confirm";
            case "payments.draft-cancel" -> "draft-cancel";
            case "forecast.get" -> "forecast";
            case "bankapi.clients.get" -> "client-get";
            case "bankapi.counterparties.list" -> "counterparties";
            case "bankapi.balance.get" -> "balance";
            case "bankapi.documents.list" -> "documents";
            case "bankapi.documents.create" -> "document-create";
            case "bankapi.documents.patch" -> "document-patch";
            case "bankapi.documents.sign" -> "document-sign";
            case "bankapi.search" -> "universal-search";
            default -> operation;
        };
    }

    public MockBankProperties.Mode modeFor(String operation) {
        return properties.modeFor(operationKey(operation));
    }

    /** Должен ли вызов операции упасть (500). */
    public boolean shouldFail(String operation) {
        MockBankProperties.Mode mode = modeFor(operation);
        return switch (mode) {
            case ERROR500 -> true;
            case FLAKY -> flakyCounters.computeIfAbsent(operationKey(operation), k -> new AtomicInteger())
                    .incrementAndGet() <= properties.getFlakyFailures();
            default -> false; // HAPPY, EMPTY (empty осмыслен только для поиска)
        };
    }

    /** Задержка перед обработкой (демо таймаутов). */
    public Duration latency() {
        return properties.getLatency().sample();
    }

    /** Сброс flaky-счётчиков (админ reset). */
    public void resetFlaky() {
        flakyCounters.clear();
    }
}