package com.enerjy.bankService.agent.cache;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Метрики NLU-кэша (Wave 5, Stage 4; CACHE_PLAN §7).
 *
 * <ul>
 *   <li>{@code cache_hit_rate} = попадания (шаги 2–6) / всего NLU-запросов;</li>
 *   <li>{@code llm_calls_saved} = сколько вызовов тяжёлой модели не произошло.</li>
 * </ul>
 *
 * <p>Счётчики инкрементируются КОДОМ (не моделью) в процессе каскада и
 * привязываются к шагу трейса ({@code trace_step.step_type = 'nlu.cache'}) —
 * оркестратор пишет шаг {@code nlu.cache} с evidence метрик. По завершении
 * демо-сценария вызывается {@link #snapshotLog()} — снапшот уходит в лог.
 */
@Slf4j
@Service
public class CacheMetrics {

    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong llmCallsSaved = new AtomicLong();

    /** Зафиксировать NLU-запрос (всегда, независимо от исхода). */
    public void recordRequest() {
        totalRequests.incrementAndGet();
    }

    /** Зафиксировать попадание кэша (шаги 2–6): +1 hit и +1 сэкономленный вызов LLM. */
    public void recordHit() {
        hits.incrementAndGet();
        llmCallsSaved.incrementAndGet();
    }

    public long totalRequests() {
        return totalRequests.get();
    }

    public long hits() {
        return hits.get();
    }

    public long llmCallsSaved() {
        return llmCallsSaved.get();
    }

    /** Доля попаданий (0..1); 0, если запросов ещё не было. */
    public double cacheHitRate() {
        long total = totalRequests.get();
        return total == 0 ? 0.0 : (double) hits.get() / total;
    }

    /** Снапшот метрик для лога/демо. */
    public String snapshotLog() {
        String line = "NLU-кэш метрики: total=%d, hits=%d, cache_hit_rate=%.3f, llm_calls_saved=%d"
                .formatted(totalRequests.get(), hits.get(), cacheHitRate(), llmCallsSaved.get());
        log.info(line);
        return line;
    }
}