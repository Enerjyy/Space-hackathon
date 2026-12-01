package com.enerjy.bankService.trace;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Реализация TraceSink поверх БД (§5.3): trace_step, trace_api_call, trace_evidence.
 * Использует JdbcTemplate, а не JPA-сущности: схема владеет PG enum'ами,
 * JSONB и partial-индексами, которые Hibernate только валидирует (ADR-4).
 *
 * Контекст шага держится в ThreadLocal: оркестратор открывает шаг,
 * адаптер внутри него логирует вызовы API «так же, как будет логировать реальный API».
 */
@Slf4j
@Service
public class TraceService implements TraceSink {

    private final JdbcTemplate jdbc;
    private final ThreadLocal<Long> currentStep = new ThreadLocal<>();
    private final ThreadLocal<Long> lastApiCallId = new ThreadLocal<>();

    public TraceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- шаги сценария (trace_step) ----

    /** Открыть шаг: вставить строку со статусом RUNNING и вернуть её id. */
    public long startStep(UUID sessionId, String intent, String stepType) {
        Long id = jdbc.queryForObject(
                "INSERT INTO trace_step (session_id, seq, intent, step_type, status, started_at) "
                        + "VALUES (?, (SELECT COALESCE(MAX(seq), 0) + 1 FROM trace_step WHERE session_id = ?), "
                        + "?, ?, 'RUNNING'::step_status, now()) RETURNING id",
                Long.class, sessionId, sessionId, intent, stepType);
        return id == null ? -1 : id;
    }

    /** Закрыть шаг: статус, время окончания, латентность. */
    public void finishStep(long stepId, StepStatus status) {
        jdbc.update("UPDATE trace_step SET status = ?::step_status, finished_at = now(), "
                        + "latency_ms = EXTRACT(EPOCH FROM (now() - started_at)) * 1000 WHERE id = ?",
                status.name(), stepId);
    }

    // ---- контекст шага для адаптера ----

    /**
     * Скоуп текущего шага: вызовы {@link TraceSink#recordApiCall} внутри
     * привязываются к этому шагу. Закрытие возвращает прежний контекст.
     */
    public StepScope openStep(long stepId) {
        Long previous = currentStep.get();
        currentStep.set(stepId);
        return new StepScope(previous);
    }

    public final class StepScope implements AutoCloseable {
        private final Long previous;

        private StepScope(Long previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (previous == null) {
                currentStep.remove();
            } else {
                currentStep.set(previous);
            }
        }
    }

    /** id последнего записанного в рамках скоупа trace_api_call (для origin у trace_evidence). */
    public long lastApiCallId() {
        Long id = lastApiCallId.get();
        return id == null ? -1 : id;
    }

    // ---- TraceSink ----

    @Override
    public long recordApiCall(String operation, String requestBody, String responseBody,
                              String envelopeStatus, String errorCode, boolean isMock) {
        Long stepId = currentStep.get();
        if (stepId == null) {
            log.warn("Вызов API {} вне шага — trace_api_call не записан", operation);
            return -1;
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO trace_api_call (step_id, operation, request_body, response_body, "
                        + "envelope_status, error_code, is_mock) "
                        + "VALUES (?, ?, ?::jsonb, ?::jsonb, ?, ?, ?) RETURNING id",
                Long.class, stepId, operation, requestBody, responseBody,
                envelopeStatus, errorCode, isMock);
        long idLong = id == null ? -1 : id;
        lastApiCallId.set(idLong);
        return idLong;
    }

    @Override
    public void recordEvidence(String field, String value, FactSource source, String origin) {
        Long stepId = currentStep.get();
        if (stepId == null) {
            log.warn("Факт {} вне шага — trace_evidence не записан", field);
            return;
        }
        jdbc.update("INSERT INTO trace_evidence (step_id, field, value, source, origin) "
                        + "VALUES (?, ?, ?, ?::fact_source, ?)",
                stepId, field, value, source.name(), origin);
    }

    // ---- чтение трейса (Explainer, Wave 3) ----

    /** Шаг сессии в порядке выполнения. */
    public record StepRow(long id, int seq, String intent, String stepType, String status) {
    }

    /** Факт/допущение шага. */
    public record EvidenceRow(long stepId, String field, String value, FactSource source, String origin) {
    }

    /** Все шаги сессии по seq — для детерминированного объяснения «почему?». */
    public List<StepRow> stepsBySession(UUID sessionId) {
        return jdbc.query("SELECT id, seq, intent, step_type, status FROM trace_step "
                        + "WHERE session_id = ? ORDER BY seq, id",
                (rs, n) -> new StepRow(rs.getLong("id"), rs.getInt("seq"),
                        rs.getString("intent"), rs.getString("step_type"),
                        rs.getString("status")),
                sessionId);
    }

    /** Все evidence сессии по шагам — ядро объяснимости (§5.3). */
    public List<EvidenceRow> evidenceBySession(UUID sessionId) {
        return jdbc.query("SELECT e.step_id, e.field, e.value, e.source::text, e.origin "
                        + "FROM trace_evidence e JOIN trace_step s ON s.id = e.step_id "
                        + "WHERE s.session_id = ? ORDER BY s.seq, s.id, e.id",
                (rs, n) -> new EvidenceRow(rs.getLong("step_id"), rs.getString("field"),
                        rs.getString("value"), FactSource.valueOf(rs.getString("source")),
                        rs.getString("origin")),
                sessionId);
    }
}
