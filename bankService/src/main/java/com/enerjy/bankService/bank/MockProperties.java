package com.enerjy.bankService.bank;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.HashMap;
import java.util.Map;

/**
 * Настройки мок-слоя банка (ADR-3, §6 карты задачи).
 *
 * Режим задаётся глобально ({@code mock.mode}) и/или per-operation
 * ({@code mock.operations.search=flaky}, {@code mock.operations.draft-confirm=error500}).
 * Per-operation режим имеет приоритет над глобальным; режим EMPTY осмыслен
 * только для поиска — остальные операции при EMPTY ведут себя как глобальный режим.
 */
@Validated
@ConfigurationProperties(prefix = "mock")
public class MockProperties {

    /** Режимы сбоев мока для демо (§6 карты задачи). */
    public enum Mode {
        /** Всё работает, ответы из синтетики/fixtures. */
        HAPPY,
        /** Поиск всегда возвращает пустой результат. */
        EMPTY,
        /** Мок всегда отвечает 500. */
        ERROR500,
        /** N-й вызов операции падает 500, следующий — OK (демо ретрая). */
        FLAKY
    }

    /** Текущий глобальный режим мока. */
    private Mode mode = Mode.HAPPY;

    /**
     * Per-operation режимы. Ключи — короткие имена операций:
     * search, draft-create, draft-confirm, draft-cancel, forecast
     * (см. {@link MockBankAdapter#operationKey(String)}).
     */
    private Map<String, Mode> operations = new HashMap<>();

    /** Сколько первых вызовов операции режима FLAKY падают с 500. */
    private int flakyFailures = 1;

    /**
     * Явный путь к каталогу contracts/. Пустая строка — авто-поиск
     * (contracts, ../contracts, ../../contracts).
     */
    private String contractsPath = "";

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    public Map<String, Mode> getOperations() {
        return operations;
    }

    public void setOperations(Map<String, Mode> operations) {
        this.operations = operations;
    }

    public int getFlakyFailures() {
        return flakyFailures;
    }

    public void setFlakyFailures(int flakyFailures) {
        this.flakyFailures = flakyFailures;
    }

    public String getContractsPath() {
        return contractsPath;
    }

    public void setContractsPath(String contractsPath) {
        this.contractsPath = contractsPath;
    }

    /** Эффективный режим операции: per-operation переопределяет глобальный. */
    public Mode modeFor(String operationKey) {
        Mode perOperation = operations.get(operationKey);
        return perOperation != null ? perOperation : mode;
    }
}
