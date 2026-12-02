package com.enerjy.bankService.mockbank;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * Настройки мок-банка (MOCK_BANK_PLAN §6).
 *
 * Режим задаётся глобально ({@code mockbank.mode}) и/или per-operation
 * ({@code mockbank.operations.draft-confirm=error500}); per-operation приоритетнее.
 * EMPTY осмыслен только для поиска. FLAKY: N первых вызовов операции → 500, следующий → OK.
 * Latency — случайная задержка в [minMs, maxMs] (демо таймаутов).
 */
@ConfigurationProperties(prefix = "mockbank")
public class MockBankProperties {

    public enum Mode {
        HAPPY, EMPTY, ERROR500, FLAKY
    }

    /** Глобальный режим. */
    private Mode mode = Mode.HAPPY;

    /** Per-operation режимы: search | draft-create | draft-confirm | draft-cancel | forecast. */
    private Map<String, Mode> operations = new HashMap<>();

    /** Сколько первых вызовов операции режима FLAKY падают с 500. */
    private int flakyFailures = 1;

    /** Симуляция задержки. */
    private final Latency latency = new Latency();

    /** Путь к contracts/ (пусто = авто-поиск). */
    private String contractsPath = "";

    /** Путь к bank-api/ (fixtures + generated); пусто = авто-поиск. */
    private String bankApiPath = "";

    public static class Latency {
        private long minMs = 0;
        private long maxMs = 0;

        public long getMinMs() { return minMs; }
        public void setMinMs(long minMs) { this.minMs = minMs; }
        public long getMaxMs() { return maxMs; }
        public void setMaxMs(long maxMs) { this.maxMs = maxMs; }

        public Duration sample() {
            long lo = Math.max(0, minMs);
            long hi = Math.max(lo, maxMs);
            if (hi == 0) {
                return Duration.ZERO;
            }
            long span = hi - lo;
            long extra = span == 0 ? 0 : java.util.concurrent.ThreadLocalRandom.current().nextLong(span + 1);
            return Duration.ofMillis(lo + extra);
        }
    }

    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }

    public Map<String, Mode> getOperations() { return operations; }
    public void setOperations(Map<String, Mode> operations) { this.operations = operations; }

    public int getFlakyFailures() { return flakyFailures; }
    public void setFlakyFailures(int flakyFailures) { this.flakyFailures = flakyFailures; }

    public Latency getLatency() { return latency; }

    public String getContractsPath() { return contractsPath; }
    public void setContractsPath(String contractsPath) { this.contractsPath = contractsPath; }

    public String getBankApiPath() { return bankApiPath; }
    public void setBankApiPath(String bankApiPath) { this.bankApiPath = bankApiPath; }

    /** Эффективный режим операции: per-operation переопределяет глобальный. */
    public Mode modeFor(String operationKey) {
        Mode perOperation = operations.get(operationKey);
        return perOperation != null ? perOperation : mode;
    }
}