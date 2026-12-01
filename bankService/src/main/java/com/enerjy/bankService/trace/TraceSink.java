package com.enerjy.bankService.trace;

/**
 * Точка записи вызовов BankPort в аудит (§5.3 trace_api_call).
 * Мок и будущий реальный адаптер логируют себя одинаково (is_mock = true/false).
 * Шаг (trace_step), в контексте которого происходит вызов, задаётся
 * {@link TraceService#openStep(long)} — ThreadLocal-скоуп оркестратора.
 */
public interface TraceSink {

    /**
     * @return id строки trace_api_call (для указания в origin у trace_evidence)
     */
    long recordApiCall(String operation, String requestBody, String responseBody,
                       String envelopeStatus, String errorCode, boolean isMock);

    /** Факт или допущение (§5.3 trace_evidence, FactSource). */
    void recordEvidence(String field, String value, FactSource source, String origin);
}
